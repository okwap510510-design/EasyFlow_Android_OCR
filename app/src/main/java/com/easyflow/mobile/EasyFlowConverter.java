package com.easyflow.mobile;

import org.w3c.dom.*;
import org.xml.sax.InputSource;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

public final class EasyFlowConverter {
    private EasyFlowConverter() {}

    private static final String NS_MAIN = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";
    private static final String NS_REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    private static final Set<String> SPECIAL_HOLIDAYS = new HashSet<>();

    public static class Record {
        public final String[] v = new String[15];
        Record(String... values) {
            for (int i = 0; i < v.length; i++) v[i] = i < values.length && values[i] != null ? values[i] : "";
        }
        String key() { return String.join("\u001F", v); }
    }

    public static class SourceResult {
        public final List<Record> records;
        public final int sheetsScanned;
        SourceResult(List<Record> records, int sheetsScanned) {
            this.records = records;
            this.sheetsScanned = sheetsScanned;
        }
    }

    private static void tryFeature(DocumentBuilderFactory f, String feature, boolean value) {
        try { f.setFeature(feature, value); } catch (Exception ignored) {}
    }

    private static DocumentBuilder builder() throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(true);
        // Android 各版本內建 XML parser 支援的 feature 不完全相同。
        // 安全選項採 best-effort，避免因「不支援某個 feature」導致整份 xlsx 無法讀取。
        tryFeature(f, "http://apache.org/xml/features/disallow-doctype-decl", true);
        tryFeature(f, "http://xml.org/sax/features/external-general-entities", false);
        tryFeature(f, "http://xml.org/sax/features/external-parameter-entities", false);
        tryFeature(f, "http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        try { f.setXIncludeAware(false); } catch (Exception ignored) {}
        try { f.setExpandEntityReferences(false); } catch (Exception ignored) {}
        return f.newDocumentBuilder();
    }

    private static Document parse(byte[] b) throws Exception {
        return builder().parse(new ByteArrayInputStream(b));
    }

    private static byte[] xmlBytes(Document doc) throws Exception {
        Transformer t = TransformerFactory.newInstance().newTransformer();
        t.setOutputProperty(OutputKeys.ENCODING, "UTF-8");
        t.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "no");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        t.transform(new DOMSource(doc), new StreamResult(out));
        return out.toByteArray();
    }

    private static Map<String, byte[]> unzip(InputStream in) throws IOException {
        LinkedHashMap<String, byte[]> map = new LinkedHashMap<>();
        try (ZipInputStream zis = new ZipInputStream(new BufferedInputStream(in))) {
            ZipEntry e;
            byte[] buf = new byte[8192];
            while ((e = zis.getNextEntry()) != null) {
                if (!e.isDirectory()) {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    int n;
                    while ((n = zis.read(buf)) > 0) out.write(buf, 0, n);
                    map.put(e.getName(), out.toByteArray());
                }
                zis.closeEntry();
            }
        }
        return map;
    }

    private static String local(Node n) {
        String s = n.getLocalName();
        return s != null ? s : n.getNodeName();
    }

    private static Element firstByLocal(Node parent, String name) {
        NodeList all = parent.getChildNodes();
        for (int i = 0; i < all.getLength(); i++) {
            Node n = all.item(i);
            if (n instanceof Element && name.equals(local(n))) return (Element) n;
        }
        return null;
    }

    private static List<Element> childrenByLocal(Node parent, String name) {
        ArrayList<Element> out = new ArrayList<>();
        NodeList all = parent.getChildNodes();
        for (int i = 0; i < all.getLength(); i++) {
            Node n = all.item(i);
            if (n instanceof Element && name.equals(local(n))) out.add((Element) n);
        }
        return out;
    }

    private static String allTextByLocal(Node parent, String name) {
        StringBuilder sb = new StringBuilder();
        NodeList all = ((Element) parent).getElementsByTagNameNS("*", name);
        for (int i = 0; i < all.getLength(); i++) sb.append(all.item(i).getTextContent());
        return sb.toString();
    }

    private static List<String> sharedStrings(Map<String, byte[]> zip) throws Exception {
        byte[] b = zip.get("xl/sharedStrings.xml");
        if (b == null) return Collections.emptyList();
        Document d = parse(b);
        NodeList sis = d.getElementsByTagNameNS("*", "si");
        ArrayList<String> out = new ArrayList<>();
        for (int i = 0; i < sis.getLength(); i++) out.add(allTextByLocal(sis.item(i), "t"));
        return out;
    }

    private static int colIndex(String ref) {
        if (ref == null) return -1;
        Matcher m = Pattern.compile("^([A-Z]+)").matcher(ref);
        if (!m.find()) return -1;
        int n = 0;
        for (char c : m.group(1).toCharArray()) n = n * 26 + (c - 'A' + 1);
        return n - 1;
    }

    private static String cellValue(Element c, List<String> sst) {
        String t = c.getAttribute("t");
        if ("inlineStr".equals(t)) return allTextByLocal(c, "t");
        NodeList vs = c.getElementsByTagNameNS("*", "v");
        if (vs.getLength() == 0) return null;
        String raw = vs.item(0).getTextContent();
        if ("s".equals(t)) {
            try { return sst.get(Integer.parseInt(raw)); } catch (Exception ignored) { return raw; }
        }
        if (raw == null) return null;
        if (raw.matches("-?\\d+\\.0")) return raw.substring(0, raw.length() - 2);
        return raw;
    }

    private static List<String[]> sheetRows(byte[] sheetXml, List<String> sst) throws Exception {
        Document d = parse(sheetXml);
        NodeList rowNodes = d.getElementsByTagNameNS("*", "row");
        ArrayList<String[]> rows = new ArrayList<>();
        for (int i = 0; i < rowNodes.getLength(); i++) {
            Element row = (Element) rowNodes.item(i);
            String[] vals = new String[20];
            NodeList cs = row.getElementsByTagNameNS("*", "c");
            for (int j = 0; j < cs.getLength(); j++) {
                Element c = (Element) cs.item(j);
                int idx = colIndex(c.getAttribute("r"));
                if (idx >= 0 && idx < vals.length) vals[idx] = cellValue(c, sst);
            }
            rows.add(vals);
        }
        return rows;
    }

    private static class SheetRef {
        final String name, target;
        SheetRef(String name, String target) { this.name = name; this.target = target; }
    }

    private static List<SheetRef> workbookSheets(Map<String, byte[]> zip) throws Exception {
        Document wb = parse(require(zip, "xl/workbook.xml"));
        Document rel = parse(require(zip, "xl/_rels/workbook.xml.rels"));
        Map<String, String> relMap = new HashMap<>();
        NodeList rs = rel.getElementsByTagNameNS("*", "Relationship");
        for (int i = 0; i < rs.getLength(); i++) {
            Element e = (Element) rs.item(i);
            relMap.put(e.getAttribute("Id"), e.getAttribute("Target"));
        }
        ArrayList<SheetRef> out = new ArrayList<>();
        NodeList ss = wb.getElementsByTagNameNS("*", "sheet");
        for (int i = 0; i < ss.getLength(); i++) {
            Element s = (Element) ss.item(i);
            String rid = s.getAttributeNS(NS_REL, "id");
            if (rid.isEmpty()) rid = s.getAttribute("r:id");
            String target = relMap.get(rid);
            if (target == null) continue;
            target = target.replace('\\', '/');
            if (target.startsWith("/")) target = target.substring(1);
            else if (!target.startsWith("xl/")) target = "xl/" + target;
            target = normalizePath(target);
            out.add(new SheetRef(s.getAttribute("name"), target));
        }
        return out;
    }

    private static String normalizePath(String p) {
        Deque<String> st = new ArrayDeque<>();
        for (String part : p.split("/")) {
            if (part.isEmpty() || ".".equals(part)) continue;
            if ("..".equals(part)) { if (!st.isEmpty()) st.removeLast(); }
            else st.addLast(part);
        }
        return String.join("/", st);
    }

    private static byte[] require(Map<String, byte[]> zip, String name) throws IOException {
        byte[] b = zip.get(name);
        if (b == null) throw new IOException("Excel 格式異常，缺少：" + name);
        return b;
    }

    private static int inferYear(String displayName) {
        Matcher m = Pattern.compile("(20\\d{2})").matcher(displayName == null ? "" : displayName);
        return m.find() ? Integer.parseInt(m.group(1)) : LocalDate.now().getYear();
    }

    private static boolean nonDataSheet(String name) {
        String s = name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
        String[] words = {"說明","統計","彙總","總表","summary","readme","首頁","封面","名冊"};
        for (String w : words) if (s.contains(w.toLowerCase(Locale.ROOT))) return true;
        return false;
    }

    private static LocalDate parseSheetDate(String sheetName, int defaultYear) {
        String s = sheetName == null ? "" : sheetName.trim();
        String[] full = {
            "(?<!\\d)(20\\d{2})[./_-](\\d{1,2})[./_-](\\d{1,2})(?!\\d)",
            "(?<!\\d)(20\\d{2})年\\s*(\\d{1,2})月\\s*(\\d{1,2})日?"
        };
        for (String p : full) {
            Matcher m = Pattern.compile(p).matcher(s);
            if (m.find()) {
                try { return LocalDate.of(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3))); }
                catch (Exception ignored) {}
            }
        }
        String[] md = {
            "(?<!\\d)(\\d{1,2})[./_-](\\d{1,2})(?!\\d)",
            "(?<!\\d)(\\d{1,2})月\\s*(\\d{1,2})日?"
        };
        for (String p : md) {
            Matcher m = Pattern.compile(p).matcher(s);
            if (m.find()) {
                try { return LocalDate.of(defaultYear, Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))); }
                catch (Exception ignored) {}
            }
        }
        Matcher compact = Pattern.compile("(?<!\\d)(\\d{3,4})(?!\\d)").matcher(s);
        if (compact.find()) {
            String d = compact.group(1);
            int[][] cands = d.length() == 4
                    ? new int[][]{{Integer.parseInt(d.substring(0,2)), Integer.parseInt(d.substring(2))}}
                    : new int[][]{{Integer.parseInt(d.substring(0,1)), Integer.parseInt(d.substring(1))}, {Integer.parseInt(d.substring(0,2)), Integer.parseInt(d.substring(2))}};
            for (int[] c : cands) {
                try { return LocalDate.of(defaultYear, c[0], c[1]); } catch (Exception ignored) {}
            }
        }
        return null;
    }

    private static String normCard(String v) {
        if (v == null) return null;
        String s = v.trim();
        if (s.endsWith(".0")) s = s.substring(0, s.length()-2);
        if (!s.matches("\\d+")) return null;
        while (s.length() < 7) s = "0" + s;
        return s;
    }

    private static String normTime(String v) {
        if (v == null || v.trim().isEmpty()) return null;
        String s = v.trim().replace(":", "");
        if (s.endsWith(".0")) s = s.substring(0, s.length()-2);
        if (!s.matches("\\d+")) return null;
        while (s.length() < 4) s = "0" + s;
        int hh, mm;
        try {
            hh = Integer.parseInt(s.substring(0, s.length()-2));
            mm = Integer.parseInt(s.substring(s.length()-2));
        } catch (Exception e) { return null; }
        if (hh == 24) hh = 0;
        if (hh > 24 || mm > 59) return null;
        return String.format(Locale.ROOT, "%02d:%02d", hh, mm);
    }

    private static String fmtDate(LocalDate d) { return d.getYear()+"/"+d.getMonthValue()+"/"+d.getDayOfMonth(); }
    private static String val(String[] r, int i) { return i >= 0 && i < r.length && r[i] != null ? r[i] : ""; }

    public static SourceResult collectRecords(InputStream xlsx, String displayName) throws Exception {
        Map<String, byte[]> zip = unzip(xlsx);
        List<String> sst = sharedStrings(zip);
        int year = inferYear(displayName);
        ArrayList<Record> records = new ArrayList<>();
        int sheetsScanned = 0;
        for (SheetRef sh : workbookSheets(zip)) {
            if (nonDataSheet(sh.name)) continue;
            LocalDate base = parseSheetDate(sh.name, year);
            if (base == null) continue;
            byte[] sx = zip.get(sh.target);
            if (sx == null) continue;
            sheetsScanned++;
            List<String[]> rows = sheetRows(sx, sst);
            boolean hasShift = false;
            for (int i = 0; i < Math.min(8, rows.size()); i++) if ("班別".equals(val(rows.get(i), 2))) { hasShift = true; break; }
            for (String[] r : rows) {
                String card = normCard(val(r,0));
                String name = val(r,1).trim();
                if (card == null || name.isEmpty()) continue;
                String shift, start, end, machine, order, product, content;
                if (hasShift) {
                    shift = val(r,2).trim(); start = normTime(val(r,3)); end = normTime(val(r,4));
                    machine = val(r,7); order = val(r,8); product = val(r,9); content = val(r,14);
                } else {
                    shift = ""; start = normTime(val(r,2)); end = normTime(val(r,3));
                    machine = val(r,6); order = val(r,7); product = val(r,8); content = val(r,13);
                }
                if (start == null || end == null) continue;
                int sm = Integer.parseInt(start.substring(0,2))*60 + Integer.parseInt(start.substring(3));
                int em = Integer.parseInt(end.substring(0,2))*60 + Integer.parseInt(end.substring(3));
                LocalDate startDate = base;
                if ("晚班".equals(shift) || "大夜班".equals(shift) || (shift.isEmpty() && sm < 8*60)) startDate = base.plusDays(1);
                LocalDate endDate = em <= sm ? startDate.plusDays(1) : startDate;
                String otType, otKind;
                if (SPECIAL_HOLIDAYS.contains(base.toString())) { otType="節日加班"; otKind="節日"; }
                else if (base.getDayOfWeek().getValue() <= 5) { otType="平日加班"; otKind="平日延後"; }
                else if (base.getDayOfWeek().getValue() == 6) { otType="休息日加班"; otKind="休息日"; }
                else { otType="假日加班"; otKind="假日"; }
                String reason = "";
                for (String x : new String[]{product, content, order, machine}) if (x != null && !x.trim().isEmpty()) { reason = x.trim(); break; }
                records.add(new Record(card,name,"","",otType,otKind,fmtDate(base),fmtDate(startDate),start,fmtDate(endDate),end,"是","","否",reason));
            }
        }
        return new SourceResult(records, sheetsScanned);
    }

    public static List<Record> dedupe(List<Record> in) {
        LinkedHashMap<String, Record> map = new LinkedHashMap<>();
        for (Record r : in) map.putIfAbsent(r.key(), r);
        return new ArrayList<>(map.values());
    }

    public static String outputName(List<Record> records) {
        HashSet<String> ym = new HashSet<>(); HashSet<String> years = new HashSet<>();
        for (Record r : records) {
            try {
                String[] p = r.v[6].split("/");
                String y = p[0]; String m = String.format(Locale.ROOT, "%02d", Integer.parseInt(p[1]));
                years.add(y); ym.add(y+"-"+m);
            } catch (Exception ignored) {}
        }
        if (ym.size()==1) return "EasyFlow_加班匯入_" + ym.iterator().next() + "_手機合併美化版.xlsx";
        if (years.size()==1) return "EasyFlow_加班匯入_" + years.iterator().next() + "_多月份_手機合併美化版.xlsx";
        return "EasyFlow_加班匯入_多檔案_手機合併美化版.xlsx";
    }

    private static Element createTextCell(Document d, String ref, String value, String style) {
        Element c = d.createElementNS(NS_MAIN, "c"); c.setAttribute("r", ref); c.setAttribute("s", style);
        if (value == null || value.isEmpty()) return c;
        c.setAttribute("t", "inlineStr");
        Element is = d.createElementNS(NS_MAIN, "is");
        Element t = d.createElementNS(NS_MAIN, "t"); t.setTextContent(value);
        is.appendChild(t); c.appendChild(is); return c;
    }

    private static Element addSide(Document d, Element border, String name, String style) {
        Element side = d.createElementNS(NS_MAIN, name);
        if (style != null) {
            side.setAttribute("style", style);
            Element color = d.createElementNS(NS_MAIN, "color"); color.setAttribute("rgb", "FF000000"); side.appendChild(color);
        }
        border.appendChild(side); return side;
    }

    private static class StyledXml { byte[] styles, sheet; StyledXml(byte[] s, byte[] h){styles=s;sheet=h;} }

    private static StyledXml applyBlackGrid(byte[] stylesXml, byte[] sheetXml, int lastRow) throws Exception {
        Document styles = parse(stylesXml); Document sheet = parse(sheetXml);
        Element borders = (Element) styles.getElementsByTagNameNS("*", "borders").item(0);
        Element cellXfs = (Element) styles.getElementsByTagNameNS("*", "cellXfs").item(0);
        if (borders == null || cellXfs == null) return new StyledXml(stylesXml, sheetXml);
        Map<String,Integer> borderIds = new HashMap<>();
        for (int top=0; top<=1; top++) for (int bottom=0; bottom<=1; bottom++) for (int left=0; left<=1; left++) for (int right=0; right<=1; right++) {
            Element b = styles.createElementNS(NS_MAIN,"border");
            addSide(styles,b,"left",left==1?"medium":"thin"); addSide(styles,b,"right",right==1?"medium":"thin");
            addSide(styles,b,"top",top==1?"medium":"thin"); addSide(styles,b,"bottom",bottom==1?"medium":"thin"); addSide(styles,b,"diagonal",null);
            borders.appendChild(b);
            int id = childrenByLocal(borders,"border").size()-1;
            borderIds.put(top+""+bottom+left+right,id);
        }
        borders.setAttribute("count", String.valueOf(childrenByLocal(borders,"border").size()));
        NodeList rows = sheet.getElementsByTagNameNS("*","row");
        Map<String,Integer> styleCache = new HashMap<>();
        for (int i=0;i<rows.getLength();i++) {
            Element row=(Element)rows.item(i); int rn;
            try {rn=Integer.parseInt(row.getAttribute("r"));} catch(Exception e){continue;}
            if(rn<1||rn>lastRow) continue;
            NodeList cs=row.getElementsByTagNameNS("*","c");
            for(int j=0;j<cs.getLength();j++){
                Element c=(Element)cs.item(j); int ci=colIndex(c.getAttribute("r")); if(ci<0||ci>14) continue;
                int base=0; try{base=Integer.parseInt(c.getAttribute("s"));}catch(Exception ignored){}
                String pos=(rn==1?"1":"0")+(rn==lastRow?"1":"0")+(ci==0?"1":"0")+(ci==14?"1":"0");
                String ck=base+":"+pos; Integer sid=styleCache.get(ck);
                if(sid==null){
                    List<Element> xfs=childrenByLocal(cellXfs,"xf"); if(base>=xfs.size())base=0;
                    Element xf=(Element)xfs.get(base).cloneNode(true);
                    xf.setAttribute("borderId",String.valueOf(borderIds.get(pos))); xf.setAttribute("applyBorder","1");
                    cellXfs.appendChild(xf); sid=childrenByLocal(cellXfs,"xf").size()-1; styleCache.put(ck,sid);
                }
                c.setAttribute("s",String.valueOf(sid));
            }
        }
        cellXfs.setAttribute("count",String.valueOf(childrenByLocal(cellXfs,"xf").size()));
        return new StyledXml(xmlBytes(styles),xmlBytes(sheet));
    }

    public static void writeOutput(InputStream templateXlsx, List<Record> records, OutputStream output) throws Exception {
        Map<String, byte[]> zip = unzip(templateXlsx);
        Document sheet = parse(require(zip,"xl/worksheets/sheet1.xml"));
        Element data=(Element)sheet.getElementsByTagNameNS("*","sheetData").item(0);
        if(data==null) throw new IOException("模板格式異常：找不到 sheetData");
        Element header=null;
        for(Element e:childrenByLocal(data,"row")){header=(Element)e.cloneNode(true);break;}
        while(data.hasChildNodes())data.removeChild(data.getFirstChild());
        if(header!=null)data.appendChild(header);
        String cols="ABCDEFGHIJKLMNO";
        for(int i=0;i<records.size();i++){
            int rn=i+2; Element row=sheet.createElementNS(NS_MAIN,"row"); row.setAttribute("r",String.valueOf(rn)); row.setAttribute("spans","1:15");
            for(int j=0;j<15;j++)row.appendChild(createTextCell(sheet,String.valueOf(cols.charAt(j))+rn,records.get(i).v[j],"15"));
            data.appendChild(row);
        }
        int lastRow=Math.max(1,records.size()+1);
        NodeList dims=sheet.getElementsByTagNameNS("*","dimension"); if(dims.getLength()>0)((Element)dims.item(0)).setAttribute("ref","A1:O"+lastRow);
        StyledXml sx=applyBlackGrid(require(zip,"xl/styles.xml"),xmlBytes(sheet),lastRow);
        zip.put("xl/worksheets/sheet1.xml",sx.sheet); zip.put("xl/styles.xml",sx.styles);
        try(ZipOutputStream zos=new ZipOutputStream(new BufferedOutputStream(output))){
            for(Map.Entry<String,byte[]> e:zip.entrySet()){
                zos.putNextEntry(new ZipEntry(e.getKey())); zos.write(e.getValue()); zos.closeEntry();
            }
        }
    }
}
