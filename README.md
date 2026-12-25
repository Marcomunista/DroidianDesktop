# Droidian Desktop

Prototipo Android per predisporre un ambiente Debian ARM64 rootless tramite PRoot.

## Stato della versione 0.3

Questa è una base di sviluppo, non una release pronta all'uso.

- App Android in Kotlin e Jetpack Compose.
- Schermata di installazione Debian manuale.
- Importazione prototipale di archivi rootfs tramite Storage Access Framework.
- Verifica SHA-256 e controlli anti path traversal durante l'estrazione.

## Funzionalità ancora da completare

- Integrare e configurare PRoot per ARM64.
- Gestire correttamente symlink e hardlink del rootfs Debian.
- Completare installazione, avvio e arresto dell'ambiente Debian.
- Integrare terminale Bash, APT, condivisione file e sessione desktop XFCE.
- Verificare build e funzionamento su dispositivi Android reali.

## Requisiti di sviluppo

Android Studio con Android SDK 36. Il progetto usa Kotlin, Jetpack Compose e Gradle Kotlin DSL.

## Nota hardware

L'uscita video cablata USB-C/DisplayPort non è presunta; per monitor esterni va verificato il supporto effettivo del dispositivo e valutato il casting wireless.

## Licenza

Da definire.
