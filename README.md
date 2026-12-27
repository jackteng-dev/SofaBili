# SofaBili

給 Android TV／Google TV 用的 B 站（bilibili）客戶端。排版參考手機 App，底部選單移到左側，整個用遙控器操作。

> 這是個人專案，**非官方**，和 bilibili 沒有任何關係。使用的是未公開的網頁介面，隨時可能失效；用自己的帳號登入，風險請自行評估。

## 功能

- 首頁推薦、熱門、直播、追番、影視、關注、收藏、稍後再看、觀看紀錄、訊息
- 掃碼登入；觀看進度和手機、網頁同步
- 播放：畫質、倍速、字幕、彈幕、選集、快轉預覽圖、自動連播、跳過片頭片尾
- 點讚、投幣、收藏、追番、留言、發彈幕、關注 UP 主
- 文字搜尋與語音搜尋
- 深色與淺色

### 不登入可以用什麼

首頁、熱門、直播、番劇、影視、搜尋、播放、彈幕和看留言都可以用，但畫質最高 480P，也沒有字幕。
B 站有時會限制沒有登入的裝置搜尋或看 UP 主的影片清單，登入後比較不會遇到。

## 遙控器

播放時：確認鍵暫停，左右鍵快轉，下鍵移到按鈕，再按下鍵看選集或相關影片，選單鍵開設定，返回鍵先收起控制列再離開。
清單上：長按確認鍵可以加入稍後再看或前往 UP 主頁面。

## 編譯與安裝

需要 JDK 17 以上和 Android SDK（platform 36、build-tools 36.0.0）。最低支援 Android 8.0。

1. 在專案根目錄建立 `local.properties`，填入 SDK 的位置：

       sdk.dir=C:/Users/你/AppData/Local/Android/Sdk

2. 編譯並安裝（Windows 用 `.\gradlew.bat`，其他系統用 `./gradlew`）：

       ./gradlew assembleRelease
       adb connect <電視IP>:5555
       adb install -r app/build/outputs/apk/release/app-release.apk

安裝檔用本機的 debug 金鑰簽章，換電腦編譯要先移除舊版。

### 跨區（選用）

「跨區」需要一台自己可以使用的 HTTP 代理，專案不附。在 `local.properties` 加一行再編譯：

    region.proxy=主機:連接埠

沒有設定時，這個功能會停用，其他功能不受影響。

## 程式結構

- `Api.kt`：B 站資料介面、登入 cookie、請求簽章
- `Theme.kt`：深色與淺色的配色
- `Cards.kt`：影片卡片與清單
- `MainActivity.kt`：左側選單、分頁、搜尋、關注、收藏、掃碼登入
- `PlayerActivity.kt`：播放器、遙控器按鍵、畫質與彈幕選單
- `SeasonActivity.kt`：番劇與影視的介紹、選集，可以追番／追劇
- `LiveActivity.kt`、`LiveChat.kt`：直播間與即時彈幕
- `CommentsView.kt`：播放時右側的留言與回覆
- `OwnerActivity.kt`：UP 主頁面。從關注或搜尋的「UP 主」分頁、播放選單，或在影片上長按確認鍵的選單進入
- `CardMenu.kt`：在影片上長按確認鍵的選單，以及加入／移除稍後再看
- `Queue.kt`：從稍後再看或收藏夾開啟影片時，記住清單，播完接下一部
- `WriteDialog.kt`：寫彈幕、留言和回覆的視窗，送出前會再確認一次
- `Subtitles.kt`：字幕的顯示與語言選擇
- `PartsView.kt`：播放中右側的選集欄
- `VoiceDialog.kt`：語音搜尋。直接用 Google 的語音服務，因為它自己的語音視窗在小米盒子上不會交回文字
- `SeekPreview.kt`：快轉時進度條上方的一排預覽圖
- `Skips.kt`：找出番劇的片頭片尾（B 站沒給時間時，用前後集的字幕推算）
- `Region.kt`：跨區。被 B 站以地區為由拒絕的查詢，改經 `region.proxy` 指定的代理再問一次；影片本身仍然直連
- `CoinDialog.kt`：投幣，投之前先問數量
- `Notices.kt`：訊息（回覆、@、讚、系統通知），不含私訊
- `FolderDialog.kt`：選擇要收藏到哪個收藏夾，也能新增和刪除收藏夾
- `RelatedView.kt`：播放時的相關影片
- `Controls.kt`：播放時的進度條與一排按鈕
- `SidePanel.kt`：播放時右側的設定欄（畫質、倍速、字幕、彈幕等），直播也用
- `Danmaku.kt`：彈幕解析與繪製

## 踩過的坑

影片伺服器會拒絕沒帶 `Range` 標頭的請求（騰訊雲回 567、Akamai 回 403）。ExoPlayer 從頭播放時預設不帶，
所以 `FallbackDataSource` 會補上 `Range: bytes=0-`，並在伺服器拒絕時換下一個。

## 觀看紀錄

登入後，播放時每 15 秒、暫停和離開時會把進度回報到 B 站帳號；開啟影片時會從帳號記錄的位置接著播。

「我的 › 觀看紀錄」同時列出一般影片和番劇、影視；番劇顯示看到第幾集，點進去是選集頁，可以接著看。

## 授權

程式碼以 [MIT 授權](LICENSE) 釋出。bilibili 的名稱、商標與影片內容屬於其各自的權利人，不在授權範圍內。
