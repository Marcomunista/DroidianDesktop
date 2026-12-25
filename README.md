# Droidian Desktop

Prototipo Android per predisporre un ambiente Debian ARM64 rootless tramite PRoot.

## Stato corrente

La build attuale è una **prima base Android**, non un sistema Debian completo.

Disponibile nel codice:
- Dashboard Android in Kotlin e Jetpack Compose.
- Selettore documenti Android per importare un archivio.
- Copia dell'archivio nella memoria privata dell'app.
- Calcolo SHA-256 e gestione/rimozione dell'archivio importato.
- Workflow GitHub Actions per compilare l'APK debug e pubblicarlo come artifact della CI.

Non ancora disponibile:
- Estrazione completa del rootfs (inclusi symlink e hardlink).
- Runtime PRoot ARM64.
- Avvio di Debian, Bash e APT.
- XFCE, server grafico e sessione desktop.
- Collegamento/casting verso monitor esterno.

## Build locale

Aprire il progetto con Android Studio recente, JDK 17 e Android SDK 36, quindi eseguire:

```bash
gradle :app:assembleDebug
```

La CI GitHub prova la stessa build a ogni push e pull request.

## Sicurezza e limiti

L'importazione conserva il file selezionato come archivio e ne calcola l'hash. Non esegue script, non monta immagini e non avvia codice contenuto nell'archivio. L'hash non certifica l'affidabilità della fonte.

## Roadmap

1. Rendere riproducibile la build Android e correggere gli errori CI.
2. Implementare estrazione rootfs sicura, inclusi link e permessi Unix.
3. Integrare PRoot ARM64 e bootstrap Debian.
4. Implementare shell, process lifecycle, storage condiviso e networking.
5. Integrare sessione desktop e modalità schermo esterno compatibili con il dispositivo.
