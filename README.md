# Droidian Desktop

App Android rootless per Debian ARM64, PRoot e desktop XFCE.

## Funzioni presenti nel codice
- Installazione guidata Debian Bookworm ARM64 da archivio Termux PRoot-Distro con SHA-256 fissato e verificato.
- Importazione manuale di rootfs alternativi tramite Storage Access Framework.
- Estrazione TAR/TAR.GZ/TAR.XZ con protezione path traversal, rimozione del prefisso dell'archivio Termux e ripristino dei permessi delle directory; verifica shell ELF AArch64.
- PRoot ARM64 compilato dai sorgenti upstream con NDK; binario e loader inclusi nell'APK, con allineamento ELF a 16 KB per i dispositivi Android recenti.
- Bash avviato su PTY nativo, con sessione persistente, invio comandi e tasti Ctrl+C/Ctrl+D.
- Foreground service di tipo special-use con notifica e partial wake lock per mantenere attiva la sessione Linux a lungo durante il background.
- Permesso Internet e DNS Android trasferito nel rootfs.
- Selezione di una cartella Android via SAF, bind in Debian su `/mnt/shared` e sincronizzazione manuale in entrambe le direzioni.
- Installazione guidata di XFCE, TigerVNC, noVNC e websockify tramite APT.
- Visualizzazione desktop noVNC integrata; se Android espone un display di presentazione, viene aperta anche una finestra desktop esterna.

## Limiti da verificare
- Il terminale usa un PTY reale ma l'interfaccia attuale è ancora un terminale testuale essenziale, non un emulatore completo di tutte le sequenze ANSI.
- La sessione Linux deve rimanere attiva mentre il desktop VNC è in uso; il foreground service e la ripresa affidabile in background sono ancora da completare.
- La disponibilità di display estesi dipende dal sistema Android e dalla modalità di collegamento/casting; il mirroring wireless non equivale a un monitor esteso.
- Il rootfs Debian è un'immagine Bookworm datata, da aggiornare con `apt update && apt full-upgrade` al primo avvio.
- Le prestazioni, l'accesso a periferiche e la compatibilità di PRoot devono essere provati sul Nothing Phone (3a) Lite / Android 16.
- Non è previsto accesso root Android: `-0` simula l'utente root soltanto dentro PRoot.

## Build locale

Requisiti: JDK 17, Android SDK 36, Android NDK 29.0.14206865, CMake 3.31.6, Bash, curl, tar, patch, sha256sum.

```bash
sdkmanager "platforms;android-36" "build-tools;36.0.0" "ndk;29.0.14206865" "cmake;3.31.6"
ANDROID_NDK_HOME="$ANDROID_HOME/ndk/29.0.14206865" ABIS=arm64-v8a bash scripts/proot/build.sh
gradle :app:assembleDebug
```

La CI compila PRoot, la libreria PTY e l'APK, poi esegue i test unitari. L'APK va considerato pronto solo dopo build riuscita e test sul dispositivo.

## Licenze

Il progetto è GPL-3.0-or-later. Vedere `LICENSE` e `THIRD_PARTY_NOTICES.md` per PRoot, talloc e codice PTY derivato.
