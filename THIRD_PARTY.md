# 使用的開放原始碼、字型與圖片

| 項目 | 用在哪裡 | 授權 |
| --- | --- | --- |
| [UnityCapture](https://github.com/schellingb/UnityCapture)，Copyright (c) 2018 Bernhard Schelling | 虛擬鏡頭（`driver/`，有修改） | MIT，全文在 `driver/UnityCaptureFilter.cpp` |
| [UnityCam](https://github.com/mrayy/UnityCam)，Copyright (c) 2016 MHD Yamen Saraiji | UnityCapture 的基礎 | MIT，全文在 `driver/UnityCaptureFilter.cpp` |
| DirectShow base classes，Copyright (c) 1992-2001 Microsoft Corporation | 虛擬鏡頭（`driver/streams.*`，取自 UnityCapture，有修改） | 見檔案裡的聲明 |
| [go-webview2](https://github.com/jchv/go-webview2) | 電腦視窗 | MIT |
| [go-qrcode](https://github.com/skip2/go-qrcode) | 產生 QR code | MIT |
| [go-winloader](https://github.com/jchv/go-winloader) | 載入 WebView2 | ISC |
| [golang.org/x/sys](https://pkg.go.dev/golang.org/x/sys) | Windows 功能 | BSD-3-Clause |
| [ZXing](https://github.com/zxing/zxing) core 3.5.3 | App 掃描 QR code | Apache-2.0 |
| [昭源環方 Chiron GoRound TC](https://github.com/chiron-fonts/chiron-go-round-tc)，Copyright 2025 The Chiron GoRound TC Project Authors | 中文字 | SIL OFL 1.1，見 `art/OFL.txt` |
| [Mona Sans](https://github.com/github/mona-sans)，Copyright 2022 The Mona Sans Project Authors | 英文與數字 | SIL OFL 1.1，見 `art/OFL.txt` |

字型已經縮窄、只留用到的字，並合併成「PhoneCam Thin」和「PhoneCam Text」。這兩個字型同樣以 SIL OFL 1.1 授權。

## 圖片

`art/figures/` 的雕像照片來自大都會藝術博物館的開放取用（公有領域）圖片，去背並縮小：

[眼睛](https://www.metmuseum.org/art/collection/search/255423)、[手](https://www.metmuseum.org/art/collection/search/251036)、[美杜莎](https://www.metmuseum.org/art/collection/search/204759)、[另一座頭像](https://www.metmuseum.org/art/collection/search/255694)、[古風時期頭像](https://www.metmuseum.org/art/collection/search/254589)、[坐著的人](https://www.metmuseum.org/art/collection/search/254597)
