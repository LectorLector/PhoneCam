# PhoneCam 手機鏡頭

讓 Android 手機變成 Windows 電腦的鏡頭，用 Wi-Fi 或 USB 線都可以。裝 App 之後，手機螢幕關掉也會繼續傳。

![電腦視窗](docs/computer.png)

<img src="docs/phone.png" width="480" alt="手機 App">

## 下載

| 裝置 | 檔案 |
| --- | --- |
| Windows 10、11（64 位元） | [PhoneCam.exe](https://github.com/LectorLector/PhoneCam/releases/latest/download/PhoneCam.exe) |
| Android 8 以上 | [PhoneCam.apk](https://github.com/LectorLector/PhoneCam/releases/latest/download/PhoneCam.apk) |

## 使用

1. 打開 `PhoneCam.exe`，第一次按「安裝」。這會裝好虛擬鏡頭，並讓防火牆允許同一個區域網路裡的手機連進來。
2. 在手機裝 App，掃描電腦視窗裡「Wi-Fi」那一頁的 QR code。用 USB 線的話，照「USB 線」那一頁的步驟，App 可以直接從電腦裝進手機。
3. 在 Zoom、Discord、OBS 或瀏覽器的鏡頭選單選「Phone Camera」。安裝前就開著的程式要完全關掉再打開。

不想裝 App，可以用手機相機掃同一個 QR code，改用網頁版。網頁版的螢幕要一直開著。其他注意事項寫在 [README.txt](README.txt)。

只傳畫面，不傳聲音。Windows 內建的「相機」App 看不到這個鏡頭。

## 運作方式

- 手機把每一格畫面壓成 JPEG，直接送到電腦，不經過其他伺服器。
- Wi-Fi 連線有加密。QR code 裡有配對碼和電腦金鑰的指紋，App 只相信那一把金鑰。
- App 用前景服務保持相機開啟，所以使用中會有一則通知，通知上可以按「停止」。
- 電腦程式把畫面寫進共用記憶體，DirectShow 虛擬鏡頭再交給其他程式。沒有程式在看的時候不解碼。

## 自己編譯

需要 Go 1.27、JDK 21、Android SDK 35。要重新編譯虛擬鏡頭還需要 MinGW-w64。

```sh
# App。沒有設定簽章金鑰時，產生的是未簽章的 APK。
cd android && gradle assembleRelease && cd ..
cp android/app/build/outputs/apk/release/app-release*.apk assets/PhoneCam.apk

# 電腦程式。assets/PhoneCam.apk 會包在裡面，沒有這個檔也能編譯。
GOOS=windows GOARCH=amd64 go build -trimpath -ldflags "-s -w -H windowsgui" -o PhoneCam.exe .

# 測試
go test . && (cd android && gradle testReleaseUnitTest)

# 虛擬鏡頭，產生 assets/PhoneCam64.dll 和 PhoneCam32.dll
driver/build.sh
```

`PHONECAM_KEYSTORE` 和 `PHONECAM_KEYSTORE_PASSWORD` 這兩個環境變數指定 APK 的簽章金鑰。

| 資料夾 | 內容 |
| --- | --- |
| 最上層的 `.go` | 電腦程式 |
| `web/` | 電腦視窗與手機網頁版 |
| `android/` | App |
| `driver/` | 虛擬鏡頭 |
| `art/` | 字型與圖片的產生程式 |

使用的開放原始碼、字型與圖片來源寫在 [THIRD_PARTY.md](THIRD_PARTY.md)。
