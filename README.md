# visitor
Upload the contents of this folder to a GitHub repo (including the hidden `.github` folder).
Actions > Build APK > download the artifact.

- Versions: 1.0.0 to 1.0.10, then 1.1.0 ... 1.2.10, then 2.0.0. Based on the workflow run number.
- Avatars: app/src/main/assets/pfps/
- Font: app/src/main/assets/font.ttf (Comic Relief, SIL OFL). Replace to change it.
- Intro: app/src/main/assets/intro.html
- visitor.p12 signs every build so updates install over each other. Keep the repo private.
- No TURN server: some mobile/office networks won't connect. Screen only, no audio.
