# Architektonická analýza: XtraATV vs. Xtra-Kick

Viz kompletní analýzu níže – tento projekt (`xtra-kick-tv`) vychází z báze **XtraATV** (`razeNFR/XtraATV`, Android TV UI/UX) a portuje do ní kompletní Kick.com backend, autentizaci, přehrávání a Centrifugo chat z **Xtra-Kick** (`tibor1234567895/Xtra-Kick`).

- **Báze:** `XtraATV` (Compose for TV + XML ViewBinding, `androidx.tv:tv-material`, `XtraModule` DI)
- **Portovaný backend:** `Xtra-Kick` (`KickRepository`, `KickPublicApiRepository`, `KickOfficialApiClient`, `KickCentrifugoChatWebSocket`, `MasterEmoteManager`, `AuthRepository`, `KickWebSessionManager`, Kick `PlayerRepository` + Media3)
- **Klíčové UI modely:** sjednocené `Stream`, `User`, `Game`, `Video`, `Clip` podporující jak TV komponenty z `XtraATV`, tak Kick mapování z `Xtra-Kick`.
