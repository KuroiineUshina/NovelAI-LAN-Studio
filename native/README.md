# LAN Studio Native 1.1.2

[릴리즈와 설치 안내](https://github.com/KuroiineUshina/NovelAI-LAN-Studio/releases/tag/android-native-v1.1.2)

## Android 빌드

JDK 21, Android SDK 36, Python과 Android SDK 경로를 준비합니다. 저장소 루트에서 다음 명령을 실행합니다. 일부 통합 테스트는 PC 서버의 Python 환경을 사용합니다.

```powershell
python -m pip install -r requirements-dev.txt fonttools
Set-Location native
python -B tools/compact_fonts.py
.\gradlew.bat :app:testStandardDebugUnitTest :app:assembleStandardRelease -PmobileFonts
```

빌드 결과는 `app/build/outputs/apk/standard/release/app-standard-release.apk`입니다. 개인 빌드에는 각 개발 환경의 서명 인증서가 사용됩니다. 공식 첨부 파일과 서명이 다르면 덮어쓸 수 없습니다. 기존 데이터를 보호하려면 별도 시험용 기기를 사용하세요.

## Windows 서버 빌드

저장소 루트에서 `python -m pip install -r requirements-dev.txt`를 실행한 뒤 frontend 폴더에서 `npm ci`, `npm test`, `npm run build`를 순서대로 실행하세요. 루트에서 `python -m PyInstaller NovelAI-LAN-Studio.spec`을 실행하면 dist 폴더에 실행 파일이 만들어집니다.

기존 웹뷰 앱 소스는 저장소의 android 폴더, 네이티브 앱 소스는 native 폴더에 있습니다.
