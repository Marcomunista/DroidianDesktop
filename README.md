# Droidian Desktop

App Android rootless per avviare Debian ARM64 tramite PRoot.

## Stato

Questa è una build di sviluppo. Le funzionalità devono superare la CI e i test su dispositivo prima di essere considerate stabili.

### Implementato nel codice
- Importazione di un rootfs Debian ARM64 tramite selettore documenti Android.
- Estrazione TAR/TAR.GZ/TAR.XZ con controlli anti path traversal.
- Verifica che la shell del rootfs sia un eseguibile ELF AArch64.
- Sorgenti e script riproducibili per compilare PRoot ARM64 con Android NDK 29.
- Packaging di PRoot e loader nativi dentro l'APK (cartella jniLibs, estrazione legacy).
- Avvio del processo PRoot con bind di /dev, /proc e /sys, root simulato e shell Bash.
- Prima interfaccia terminale a comandi, con invio di comandi alla shell persistente.
- DNS del container aggiornato con i resolver Android; permesso INTERNET dichiarato.

### Ancora da completare
- Terminale PTY completo (controllo job, curses, input raw e rendering ANSI).
- Installazione guidata di Debian con download e verifica del rootfs, invece dell'importazione manuale.
- XFCE e server X11/Wayland integrato.
- Condivisione cartelle Android e gestione SAF.
- Sessioni in foreground service e ripresa affidabile in background.
- Casting/desktop su display wireless; HDMI diretto non va dato per scontato sul dispositivo.
- Test reale su Nothing Phone (3a) Lite con Android 16.

## Build locale

Requisiti: JDK 17, Android SDK 36, Android NDK 29.0.14206865, Bash, curl, tar, patch, sha256sum.

```bash
sdkmanager "platforms;android-36" "build-tools;36.0.0" "ndk;29.0.14206865"
ANDROID_NDK_HOME="$ANDROID_HOME/ndk/29.0.14206865" ABIS=arm64-v8a bash scripts/proot/build.sh
gradle :app:assembleDebug
```

La CI esegue la stessa compilazione e i test unitari. L'APK è considerato utilizzabile solo dopo una build riuscita e test sul dispositivo.

## PRoot / talloc

Il build script usa sorgenti upstream versionate e verifica gli SHA-256 prima della compilazione:
- PRoot Termux v5.1.107.96 (GPL-2.0-or-later).
- talloc 2.5.0 (LGPL-3.0-or-later).

Vedere `scripts/proot/` per configurazione e patch. I binari generati non sono committati nel repository: la CI li compila e li inserisce nell'APK.

PTY native per Bash interattiva incluso nella build NDK.
