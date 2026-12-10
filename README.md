# karoo3-RR – Velometry RR, an extension for Hammerhead Karoo

An extension for Hammerhead Karoo 3 (and Karoo 2) that adds:

- **Full-screen data fields** – a ride page (speed, power with % FTP and W/kg, heart rate, cadence, grade and climb,
  wind relative to the direction of travel, distance, elevation gain, temperature) and a **trainer page** (power
  against the target, workout interval with countdown, workout preview, time to finish). Power, heart rate and grade
  zones in Karoo colours, numbers filling the whole tile; plus a compact field to sit under the map.
- **Live DFA α1** from a chest strap right on the display – as a separate field and inside the heart rate tile,
  coloured by band (below the aerobic threshold / between thresholds / above the 2nd threshold).
- **RR interval recording into the FIT file** – the times between heartbeats from the strap (Polar H10, standard BLE
  Heart Rate service) are written straight into the ride's FIT file. Karoo does not store RR intervals on its own;
  with them, DFA α1 and an aerobic threshold estimate can be computed from the ride afterwards in an analysis tool.

Nothing is sent to any server – everything stays on the Karoo and in the FIT file.

Inspired by [velovigil-karoo](https://github.com/velovigil/velovigil-karoo) (virtual heart rate sensor, experience with
`extension_info.xml` and installation on Karoo 3). Differences: RR intervals go into the FIT file, nothing is sent to
a server, and the standard BLE Heart Rate service is enough instead of the Polar SDK.

> **Status:** the APK is built by GitHub Actions and the logic has JVM tests. Installation on Karoo 3 and the pages
> are verified on the device; what remains to be verified is listed under [Ověření](#ověření) (in Czech, like the
> rest of this document).

**Download:** [latest release](https://github.com/qwerts59/karoo3-rr/releases/latest)

## Jak to funguje

```
Polar H10 ──BLE (služba Heart Rate 0x180D, RR v 1/1024 s)──▶ rozšíření ──1× za s──▶ FIT `record` (developer pole)
     │                                                         │
     └──ANT+ (volitelně tep pro Karoo)──▶ Karoo                └──▶ virtuální snímač tepu „Velometry RR“ (volitelně)
```

- **Zápis do FIT** (`fitFile="true"`): po dobu záznamu jízdy rozšíření jednou za sekundu (takt = celá sekunda
  uplynulého času) zapíše do zprávy `record` údery, které od minula přišly. V pauze se údery zahazují.
- **Virtuální snímač tepu** (`scansDevices="true"`): v *Senzory → Hledat* se objeví „Velometry RR (tep z pásu)“.
  Spárovaný předává Karoo tep z téhož spojení BLE.
- **Datové pole „RR beats“**: počet úderů zapsaných v jízdě – na displeji je vidět, že záznam běží.
- **Datové pole „DFA α1“** (od 0.2.0): živé α1 z posledních 2 min úderů, přepočet po 5 s – **stejný výpočet jako
  Velometry** (`rrcore/.../Dfa.kt` je přepis `shared/dfa.ts`, shodu hlídá `DfaTest` hodnotami spočítanými Velometry).
  Barva: zelená ≥ 0,75 (pod aerobním prahem), oranžová 0,5–0,75 (mezi prahy), červená < 0,5 (nad 2. prahem).
  Bez hodnoty „–“ a důvod: odpočet prvních 2 min, „too few beats“ (výpadek pásu), „artifacts X %“ (nad 5 % se nepočítá).
  Hodnota popisuje uplynulé 2 minuty – na změnu intenzity reaguje se zpožděním ~1 min. Je to odhad.
  Pole kreslí hodnotu samo (grafické pole): číselné pole Karoo by vlastní hodnotu zaokrouhlilo na celé číslo.

- **Datové pole „Velometry map strip“** (od 0.3.0, grafické): kompaktní pole pod mapu – rychlost, výkon 3 s a tep
  v barvě zóny (hranice zón z profilu jezdce v Karoo), kadence, sklon v barvě sklonu a **profil trasy na dalších 5 km**
  po 100 m obarvený sklonem, nad ním zbytek stoupání („top in 1.4 km · ↑ 96 m“) nebo další stoupání. Profil jen při
  navigaci po trase (výškový profil a stoupání z `OnNavigationState`, poloha = délka trasy − vzdálenost do cíle);
  mimo trasu nebo bez navigace jen hodnoty. Na nízkém poli (pod ~200 px) se profil skryje. Překresluje se jen při změně.
- **Datové pole „Velometry ride page“** (od 0.4.0, grafické, přes celou stránku): rychlost s průměrem, výkon 3 s se
  zónou, % FTP, NP a průměrem, tep se zónou, kadence s průměrem, sklon (při navigaci se zbytkem stoupání), vítr vůči
  směru jízdy, vzdálenost, nastoupáno, teplota. **Vítr** Karoo rozšířením nedává – stahuje se z Open-Meteo přes HTTP
  Karoo (spojení přes telefon / Wi-Fi), jen poloha zaokrouhlená na ≈ 1 km, obnova po 15 min nebo 3 km; je to předpověď
  pro 10 m nad zemí, ne měření. Bez spojení „no wind data“.
- Pole pod mapu má dvě rozvržení: na stránce Map (Karoo 3 dá poli ~čtvrtinu displeje) **nízké** – pět hodnot v řádku (rychlost v celých km/h, desetinná část sklonu menší)
  jako vestavěná pole Karoo, čísla co největší (autoSize – největší písmo, které se do dlaždice vejde), pod nimi
  nízký profil s čárkami po km (bez navigace skrytý, čísla pak dostanou celou výšku); od ~300 px výšky **vysoké** podle návrhu.
- **Od 0.5.0 bez popisků:** hlavní stránka i nízké pole pod mapu mají místo popisků piktogramy vlevo a čísla co
  největší (autoSize), desetinná část menším písmem; jednotky vypuštěné (význam nese piktogram).
- **Od 0.6.0 nový vzhled podle návrhu** (artefakt „Velometry RR – jízdní stránka Karoo“): **barvy zón výkonu, tepu
  a sklonu jako Karoo** (paleta „Karoo“ z rozšíření Barberfish – Hammerhead barvy nezveřejňuje, ověřit na zařízení;
  `rrcore/.../RideColors.kt`); čísla přes ~85 % výšky dlaždice (`Digits.kt` – záporný svislý okraj, ověřit na
  zařízení). Hlavní stránka: jednotky malým písmem za číslem (km/h, W, °C) nebo nad ním (km, m, km/h větru), výkon se
  sloupcem štítek zóny · % FTP, **W/kg** (váha z profilu Karoo), NP, průměr; „Zx“ nad tepem, průměrná kadence nad
  kadencí, zbytek stoupání nad sklonem; kompas větru s tlustou šipkou barvou účinku (proti červeně, v zádech zeleně,
  z boku žlutě). Dlouhé hodnoty bez desetin (≥ 100 km, sklon ≤ −10 %, stoupání nad 10 km). Pole pod mapu: řádek
  rychlost / výkon / tep / kadence s piktogramy nahoře, pod ním sklon vedle profilu.
- **Od 0.6.1 živé DFA α1 v dlaždici tepu** na hlavní i trenažérové stránce (od 0.6.2 v jednom řádku se „Zx“: zóna vlevo, α1 vpravo; barva pásma: ≥ 0,75 zelená,
  0,5–0,75 žlutá, pod 0,5 červená; bez platné hodnoty „–“) – stejná hodnota jako pole „DFA α1“; stránka drží spojení
  s pásem sama. Sloupec u výkonu menším písmem (na Karoo se 4 řádky nevešly), klín sklonu se v rovině nekreslí.
- **Datové pole „Velometry trainer page“** (od 0.6.0, grafické, přes celou stránku): výkon 3 s se stejným sloupcem jako
  hlavní stránka; **interval tréninku** – číslo kroku („interval 4/8“), čas do konce kroku, cíl (výkon v barvě zóny,
  kadence), **náhled tréninku** a ukazatel výkonu vůči pásmu cíle; tep, kadence, čas jízdy a čas do konce tréninku.
  karoo-ext celý plán tréninku nedává (jen aktuální krok, počet kroků, cíl a odpočty), proto se náhled **skládá
  postupně** (`rrcore/.../WorkoutTrack.kt`): proběhlé kroky skutečnou délkou a cílem, aktuální krok,
  a **od 0.6.3 celý zbytek tréninku jako jeden šedý blok** (dřív vymyšlené stejné kroky). Časy kroku v ms (ověřeno
  jiným rozšířením na zařízení). **Od 0.6.3 odpočítává „left“ rozšíření samo:** Karoo pošle zbývající čas tréninku
  jen jednou na začátku a dál ho neaktualizuje (na zařízení stálo 55:00), takže se od něj odečítá uběhnutý čas kroků
  podle jejich odpočtu; nový celkový čas (jiný trénink) odpočet vynuluje. Chování při pauze tréninku neověřeno.
  Bez načteného tréninku „no workout“.
- **Texty na Karoo jsou anglicky** (od 0.3.0, desetinná tečka); dokumentace a komentáře zůstávají česky.

### Proč developer pole v `record`, a ne zpráva `hrv`
FIT SDK má pro RR zprávu `hrv` (78). SDK Karoo (`karoo-ext` 1.1.x, `FitEffect`) ale rozšířením dovoluje zapisovat jen
do `record` (1 Hz), `session` a `event`. Proto pevných 5 slotů na sekundu (do 300 tepů/min) a pořadové číslo úderu:

| pole (developer, číslo) | typ | jednotka | význam |
|---|---|---|---|
| `rr_interval_seq` (0) | uint32 | beats | pořadové číslo prvního úderu v záznamu; roste i u zahozených úderů |
| `rr_interval_count` (1) | uint8 | beats | kolik slotů v záznamu platí (0–5) |
| `rr_interval_1` … `_5` (2–6) | uint16 | ms | intervaly v pořadí příchodu |

Pořadové číslo řeší to, co o Karoo nevíme: zopakovaný záznam (stejné číslo) se nezapočítá dvakrát a ztracené údery
(skok v číslech – pauza, přepsaný záznam, restart) Velometry započte jako artefakty a okno DFA s nimi vynechá.
Čtení: `shared/parsers/recordRr.ts` v repozitáři Velometry; zápis: `rrcore/.../RrFitProtocol.kt`. **Při změně upravit obojí.**

Velometry bere pole jako údaj o tepu (název obsahuje „rr_interval“): bez souhlasu s tepovými daty je očištění souboru
před nahráním i na serveru odstraní, DFA α1 se počítá jen se souhlasem.

## Instalace a použití

1. **Instalace z telefonu**: odkaz
   `https://github.com/qwerts59/karoo3-rr/releases/latest/download/velometry-rr.apk`
   otevřete v prohlížeči telefonu a přes **Sdílet** ho pošlete do aplikace **Hammerhead Companion** – Karoo si APK
   stáhne a nainstaluje. Neověřená rozšíření Companion někdy odmítne („DOWNLOAD FAILED“); pak zbývá
   `adb install -r velometry-rr.apk` z počítače (ladění USB: Nastavení → Systém → Možnosti pro vývojáře).
2. Na Karoo otevřít aplikaci **Velometry RR** → *Povolit Bluetooth* (Karoo 3: Zařízení v okolí; Karoo 2: Poloha) →
   *Hledat pásy* → vybrat H10 (pás nasazený, jinak nevysílá). Bez výběru se použije první Polar H10 v dosahu.
3. Tep pro Karoo – jedna z možností:
   - **A (doporučeno)**: H10 nechat v Karoo spárovaný přes **ANT+** (ne BLE). Rozšíření si vezme BLE jen kvůli RR.
   - **B**: H10 v Karoo odebrat a v *Senzory → Hledat* spárovat **Velometry RR (tep z pásu)**.
   H10 v Karoo spárovaný přes BLE může zabrat spojení, které rozšíření potřebuje.
4. Přidat na obrazovku datové pole **RR beats** a vyjet. Číslo má během jízdy růst zhruba o tep/min.
   Volitelně pole **DFA α1** – připojí se k pásu samo, hodnotu ukáže 2 min po připojení (i před startem záznamu).
5. Soubor FIT nahrát do Velometry (se souhlasem s tepovými daty) – v detailu jízdy se objeví DFA α1.

## Sestavení a vydání

- Workflow `.github/workflows/release.yml` sestaví APK při každé změně na `main` (nebo ručně: Actions → release →
  Run workflow). Je-li `versionName` v `app/build.gradle.kts` nová, vydá release `v<verze>` s `velometry-rr.apk`,
  ikonou a `manifest.json` (Karoo podle něj nabízí aktualizace – `MANIFEST_URL` v `AndroidManifest.xml`).
  **Nová verze = zvýšit `versionName` i `versionCode`.**
- Podpis: tajemství repozitáře `KAROO_KEYSTORE_B64`, `KAROO_KEYSTORE_PASSWORD`, `KAROO_KEY_ALIAS`, `KAROO_KEY_PASSWORD`.
  Bez nich se podepíše ladicím klíčem runneru, který je při každém běhu jiný – novou verzi pak nejde nainstalovat přes
  starou (nejdřív odinstalovat).
- Lokálně (Android SDK 34, JDK 17, token GitHubu s `read:packages` pro karoo-ext):
  ```bash
  export GPR_USER=<github-uživatel> GPR_KEY=<token>
  ./gradlew :rrcore:test assembleRelease
  ```
  Jen testy logiky bez Android SDK: `./gradlew -PcoreOnly :rrcore:test`.

## Ověření

Co je potřeba udělat na skutečném Karoo 3 a zapsat do `docs/STAV.md` ve Velometry:
- APK se sestaví a nainstaluje, rozšíření se objeví v seznamu a nespadne AppStore Karoo;
- spojení s H10 přes BLE při současném ANT+ (varianta A) i jako virtuální snímač (B);
- ve FIT jsou developer pole `rr_interval_*` – zda Karoo opakuje nezměněné hodnoty a jak často se dávka přepíše
  (mezery v `rr_interval_seq` bez pauzy);
- DFA α1 ve Velometry proti Kubios / Intervals.icu na stejné jízdě;
- živé pole DFA α1: vykreslení na Karoo (velikosti polí, světlý / tmavý motiv), hodnota proti křivce ve Velometry.

Ověřeno (2026-12-09): 15 min v klidu s H10 – bez ztracených úderů (podrobně `docs/STAV.md` ve Velometry). Živé DFA
z úderů téhož souboru po sekundových dávkách dalo ve 153 z 156 oken stejnou hodnotu jako Velometry, zbylá 3 okna
na hranici okna nejvýš o 0,06.

## Struktura

| cesta | obsah |
|---|---|
| `rrcore/` | čistý Kotlin bez Androidu: `HeartRateMeasurementParser` (0x2A37), `RrBatcher` (fronta, pořadová čísla), `RrFitProtocol` (pole FIT), `Dfa` + `LiveDfa` (živé α1); testy JUnit |
| `app/.../RrExtension.kt` | služba `KarooExtension`: virtuální snímač, `startFit` (zápis po sekundách), datové pole |
| `app/.../DfaDataType.kt` | grafické datové pole DFA α1 (RemoteViews, barva pásma) |
| `app/.../HrStrap.kt` | GATT klient služby Heart Rate, opětovné připojení, uložený pás |
| `app/.../MainActivity.kt` | oprávnění a výběr pásu |
