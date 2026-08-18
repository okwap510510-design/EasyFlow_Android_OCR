EasyFlow Android｜GitHub 雲端編譯完整版
========================================

【用途】
把本資料夾的「內容」上傳到 GitHub 的 EasyFlow-Android repository 根目錄。
上傳完成後，GitHub Actions 會自動在雲端編譯 APK。

【重要】
這一版不依賴電腦上的 Gradle Wrapper。
GitHub Actions 會自動準備：
- JDK 17
- Android SDK 35
- Build Tools 35.0.0
- Gradle 8.9

【GitHub 正確的根目錄應該直接看到】
app/
build.gradle
settings.gradle
gradle.properties
README_GitHub雲端編譯.txt
.github/   （Linux 中為隱藏資料夾）

【Linux 上傳前】
1. 打開本資料夾。
2. 按 Ctrl+H 顯示隱藏檔案，確認看得到 .github。
3. Ctrl+A 全選「資料夾裡面的內容」。
4. 把全部內容拖到 GitHub 的 Upload files 大框框。
5. 不要只上傳 ZIP，也不要把外層整個 EasyFlow_Android_GitHub雲端完整版 資料夾當成一個子資料夾。
6. GitHub 下方按 Commit changes。

【第一次上傳完成後】
GitHub 會因 push 到 main 自動啟動 Build EasyFlow APK。
也可以到 Actions → Build EasyFlow APK → Run workflow 手動編譯。

【APK 在哪裡】
Actions → 點進成功的綠色勾勾工作 → 頁面下方 Artifacts → EasyFlow-APK
下載 ZIP，解壓後就是 EasyFlow.apk。

【手機 App 既有功能】
- 一次選 1～100 個 Excel
- 檔名不限
- 自動掃描所有日期分頁
- 多檔合併
- 自動去除重複資料
- 輸出外圍黑色粗框、內部黑色細實線
- 結果固定存 Download/EasyFlow/YYYYMMDD/
