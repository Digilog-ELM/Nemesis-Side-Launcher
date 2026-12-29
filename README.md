# SideLauncher (`digilog.side-launcher`)

Standalone 4-page right split-screen overlay widget for Hyundai / Kia / Genesis **NEMESIS Gen5W** head units (Android 4.4.2 KitKat, **HMG-API not required**).  
**Author: `Digilog-ELM`** | https://blog.naver.com/wing0315

현대·기아·제네시스 **NEMESIS Gen5W** 헤드유닛용 우측 분할 4페이지 오버레이 위젯입니다. **HMG-API 없이 NEMESIS 단독으로 구동**됩니다. (**제작: `Digilog-ELM`**)

---

## Features / 주요 기능 (`v0.9.5.1`)

- **NEMESIS Standalone (No HMG-API)**: Runs directly via NEMESIS `[app.0]` (`SideLauncher.apk`) + `[service.0]` (`side-launcher-svc` root Dalvik daemon) and direct runtime-resolved OEM Binder calls.
- **Multi-Vehicle Compatibility**: Supports ICE, HEV/PHEV, and EV vehicles, including automatic **USM / B-CAN (BCM+VR)** dual seat heat/vent backend detection (front + 2nd-row rear seat heaters).
- **1P Gauge (4 Styles × 3 Modes × 5 Accent Colors)**:
  - Tap: Speed → RPM → Speed+RPM
  - Swipe Up/Down: Sporty Ring / Dual Arc HUD / Classic Needle / Big Digital
  - Long-press (0.45s): 5-color palette & Drive Mode color sync (shared across all 4 pages)
- **2P Battery ↔ Fuel Level Gauge + Drive Modes (`SMART / SPORT / ECO`)**:
  - Tap gauge area to toggle between 8-bar HEV battery and Fuel Level gauge (%, E~F, DTE, Avg economy, low fuel warning).
- **3P OEM-Style Vehicle Shortcuts (13-Item Catalog incl. Rear Seat Heat + Parked Inline Edit)**:
  - Crisp OEM white vector icons with **Red LED** (front/rear seat & wheel heat), **Blue LED** (seat vent), and **Amber LED** (climate/defrost/recirc/lock).
- **4P Media Playback Info, Source Picker & Fullscreen Cover Mode**:
  - Defaults to **Phone Projection** (auto-detects Android Auto / Apple CarPlay) with idle-BT takeover protection and 3-state AA play/pause routing.
  - Tap the top source pill (`▾`) to switch between **Phone Projection · Bluetooth Audio · FM / AM Radio · USB Music**.
  - Tap album art to toggle **Fullscreen Cover Mode** (full-bleed artwork with compact track info and translucent Prev / Play-Pause / Next overlay controls), plus real-time 24-band `Visualizer(0)` FFT equalizer in standard view.
- **Layer-Aware Camera Handling**: Keeps L17/L19/L3 overlay safely below L20 hardware rear camera with sticky reverse-state filtering and self-recovery.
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
| `SideLauncher-0.9.5.1-nemesis-usb.zip` | 설치용 USB |
| `SideLauncher-0.9.5.1-nemesis-package.zip` | NEMESIS 패키지 스토어 등록용 (USB에 풀지 않음) |
| `SideLauncher-0.9.5.1-recovery-usb.zip` | 비상 제거용 USB |

USB용 zip 2개는 압축을 풀어 USB 최상위(루트)에 넣습니다. 자세한 방법은 zip 안의 `README_KO.txt`를 참고하세요.  
이 두 zip은 같은 USB에 함께 넣지 마세요. `NEMESIS.data` 파일 이름이 겹칩니다.

## 업로드 기록

### 2026-12-29 — v0.9.5.1

- 4P 미디어 재생 페이지 추가 및 고도화:
  - 기본 미디어 소스를 **폰 프로젝션**(AA/CarPlay 자동 판별)으로 변경하고 대기 중 블루투스 선점 차단
  - 상단 미디어 표시(`▾`) 터치 시 4종 선택 메뉴(폰 프로젝션 · 블루투스 오디오 · FM/AM 라디오 · USB 음악) 추가
  - 앨범아트 터치 시 **풀스크린 커버 모드**(상단 소스 선택 + 하단 곡 제목/가수명·프로그레스·이전/재생/다음 3개 반투명 버튼 오버레이) 토글 지원
  - 안드로이드 오토 3-상태 재생/일시정지 키 분기 (재생 중→음소거 `91`, 음소거 정지 중→음소거 `91`, 최초 대기/AV OFF→AV 전원 `232`)
  - 실시간 24밴드 오디오 FFT 이퀄라이저 지원
- 3P 뒷좌석 좌/우 열선 포함 13종 순정 스타일 숏컷(LED 3색 구분) 및 후방/서라운드 카메라 복귀 안정화
- NEMESIS 패키지 스토어 아이콘(`favicon=icon.png`, `version=1.2`) 및 국문·영문 병기 스토어 설명문 적용
- `SideWidgetHostTest` 212개 단위 테스트 전체 통과

| 파일 | 크기 | SHA-256 |
|---|---|---|
| `SideLauncher-0.9.5.1-nemesis-package.zip` | 147,137 B | `e1664b8cca6490ea06a64c0efbbaef699191e665ea901143ad47c37e2c23e81b` |
| `SideLauncher-0.9.5.1-nemesis-usb.zip` | 149,298 B | `929601fbd5cc5498ad204cbccec05c7c001b42d909636b4f7c4d80210e468e18` |
| `SideLauncher-0.9.5.1-recovery-usb.zip` | 1,613 B | `43673cc9fcdacf74baf6995169eaa0d60e598313e66e87fa0e8e65180938c671` |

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
