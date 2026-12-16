# SideLauncher (`digilog.side-launcher`)

Standalone 3-page right split-screen overlay widget for Hyundai / Kia / Genesis **NEMESIS Gen5W** head units (Android 4.4.2 KitKat, **HMG-API not required**).  
**Author: `Digilog-ELM`** | https://blog.naver.com/wing0315

현대·기아·제네시스 **NEMESIS Gen5W** 헤드유닛용 우측 분할 3페이지 오버레이 위젯입니다. **HMG-API 없이 NEMESIS 단독으로 구동**됩니다. (**제작: `Digilog-ELM`**)

---

## Features / 주요 기능 (`v0.9.1`)

- **NEMESIS Standalone (No HMG-API)**: Runs directly via NEMESIS `[app.0]` (`SideLauncher.apk`) + `[service.0]` (`side-launcher-svc` root Dalvik daemon) and direct runtime-resolved OEM Binder calls.
- **Multi-Vehicle Compatibility**: Supports ICE, HEV/PHEV, and EV vehicles, including automatic **USM / B-CAN (BCM+VR)** dual seat heat/vent backend detection.
- **1P Gauge (4 Styles × 3 Modes × 5 Accent Colors)**:
  - Tap: Speed → RPM → Speed+RPM
  - Swipe Up/Down: Sporty Ring / Dual Arc HUD / Classic Needle / Big Digital
  - Long-press (0.45s): 5-color palette & Drive Mode color sync
- **2P Battery ↔ Fuel Level Gauge + Drive Modes (`SMART / SPORT / ECO`)**:
  - Tap gauge area to toggle between 8-bar HEV battery and Fuel Level gauge (%, E~F, DTE, Avg economy, low fuel warning).
- **3P Vehicle Shortcuts (11-Item Catalog + Parked Inline Edit)**:
  - Climate, A/C, Steering Wheel Heat, Rear Defrost, Driver/Passenger Seat Heat & Vent, Front Defrost, Recirculation, Door Lock.
- **KO / EN Localization**: Automatic OS language detection + manual override in Settings.

## Build (Linux / Windows)

Place your existing signing keystore at `keys/digilog-elm-app.p12` and pass `APPKS_PASS` (or `keys/keystore.pass`), then run:

```bash
bash scripts/build_linux.sh
```

Or on Windows PowerShell:

```powershell
.\scripts\build.ps1 -AndroidHome "$env:ANDROID_HOME" -KeystorePass "<pass>"
```

---

## 설치 파일 (`dist/`)

| 파일 | 용도 |
|---|---|
| `SideLauncher-0.9.1-nemesis-usb.zip` | 설치용 USB |
| `SideLauncher-0.9.1-nemesis-package.zip` | NEMESIS 패키지 스토어 등록용 (USB에 풀지 않음) |
| `SideLauncher-0.9.1-recovery-usb.zip` | 비상 제거용 USB |

USB용 zip 2개는 압축을 풀어 USB 최상위(루트)에 넣습니다. 자세한 방법은 zip 안의 `README_KO.txt`를 참고하세요.
이 두 zip은 같은 USB에 함께 넣지 마세요. `NEMESIS.data` 파일 이름이 겹칩니다.

## 업로드 기록

### 2026-12-16 — v0.9.1

- NEMESIS 단독 구동 (HMG-API 불필요)
- 1P 속도/RPM 게이지(4종 디자인), 2P 배터리/연료 게이지·주행모드, 3P 차량 제어 숏컷 11종
- 한국어/영어 자동 전환
- 원본 소스와 설치 파일 업로드
- 스토어 등록용 패키지 추가: 스토어 설명을 영어로 변경, 예전 사이드런처와 동시 설치 차단 (앱 자체는 동일)

| 파일 | 크기 | SHA-256 |
|---|---|---|
| `SideLauncher-0.9.1-nemesis-package.zip` | 107,218 B | `2b4793ab721342a743f7df940a12faa51fd2816e9e558683e21981cd46617e6c` |
| `SideLauncher-0.9.1-nemesis-usb.zip` | 109,148 B | `592849ada98e2f53370641e613b86d50cfb6af57141cab857d055f13b56dfce0` |
| `SideLauncher-0.9.1-recovery-usb.zip` | 1,613 B | `2df5dea7181f0f84908679431373c0e4a11c983870e82e6a40a5240452f87347` |
