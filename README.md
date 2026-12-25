# Droidian Desktop

Prototipo Android per predisporre un ambiente Debian ARM64 rootless tramite PRoot.

## Stato corrente

Questa è una base di sviluppo: **non è ancora un ambiente Debian avviabile**.

Disponibile nel codice:
- Dashboard Android in Kotlin e Jetpack Compose.
- Importazione di un archivio tramite Storage Access Framework.
- Copia nella memoria privata dell'app e calcolo SHA-256.
- Estrazione di archivi tar, tar.gz e tar.xz.
- Verifica ELF della shell Debian e controllo dell'architettura AArch64 dopo l'estrazione.
- Controlli anti path traversal, creazione di file/directory e link simbolici/hardlink confinati al rootfs.
- Workflow GitHub Actions per compilare l'APK debug e pubblicarlo come artifact della CI.

Limiti attuali dell'estrattore:
- I device node e le FIFO vengono ignorati intenzionalmente.
- Proprietari, gruppi e ACL non vengono ripristinati.
- Archivi con formati diversi da tar, gzip o xz non sono supportati.
- L'hash SHA-256 identifica il file importato, ma non ne certifica la provenienza.

Non ancora disponibile:
- Runtime PRoot ARM64.
- Avvio effettivo di Debian, Bash e APT.
- Bind mount delle directory Android e networking controllato.
- XFCE, server grafico e sessione desktop.
- Collegamento/casting verso monitor esterno.
- Test su Nothing Phone (3a) Lite / Android 16.
- PRoot, shell interattiva, APT e desktop grafico non sono ancora integrati: questa build non va considerata un ambiente Linux completo.

## Build locale

Aprire il progetto con Android Studio recente, JDK 17 e Android SDK 36. Eseguire:

```bash
gradle :app:assembleDebug
```

La CI GitHub tenta la stessa build a ogni push e pull request.

## Roadmap

1. Build riproducibile e test automatici.
2. Verifica ARM64 del rootfs e hardening dell'estrattore.
3. Integrare PRoot ARM64 e bootstrap Debian.
4. Implementare shell, process lifecycle, storage condiviso e networking.
5. Integrare sessione desktop e modalità schermo esterno compatibili con il dispositivo.


CI verification branch.
