# Famo Maps

Native Android-app met kaart, fiets- en wandelnavigatie, openbaar vervoer en treinen, op basis van OpenStreetMap. In het Nederlands (België), met Liquid Glass, het groen van Organic Maps en de kaartkleuren van MapTilers open stijl OSM Bright.

## Wat er nu in zit (0.5)
- **Kaart** in licht en donker, met drie soorten: gewoon, topografisch (reliëf en hoogtelijnen) en satelliet.
- **Fiets- en wandelroutes** met keuze uit meerdere varianten, soorten wegen, drukke stukken en hoogteprofiel. Berekend op het toestel als de streek gedownload is, anders online.
- **Fietsknooppunten**: route langs het knooppuntennetwerk, automatisch of door zelf knopen aan te tikken. De stem zegt welk nummer je volgt. Werkt offline.
- **Navigatie** met gesproken aanwijzingen in het Vlaams (`nl-BE`, nooit een Nederlandse stem), straatnamen, herberekenen en een melding op het vergrendelscherm. Loopt door met het scherm uit.
- **Openbaar vervoer** in België, Nederland, Duitsland en Frankrijk: trein, tram, metro, bus en autocar, met overstappen, perrons en vertragingen waar de vervoerder die deelt. Ook met de fiets naar de halte. Vertrektijden per halte. Heeft internet nodig.
- **Rijdende treinen** op de kaart, met vertraging waar die gekend is: NMBS, NS, SNCF, DB, Eurostar, European Sleeper, GoVolta en andere. Van CFL is enkel de dienstregeling open. De plaats is berekend uit de tijden en de vertraging. Zoek een trein op nummer en laat de kaart meerijden.
- **Spoorweglaag** bovenop elke kaart: infrastructuur, snelheid, elektrificatie en seinen, voor België, Nederland, Luxemburg, Duitsland en Frankrijk. Zit volledig in de app en werkt dus altijd offline.
- **Zoeken** naar plaatsen, adressen en haltes. Met de spoorlaag aan ook op spoorafkorting, zoals `FGSP`.
- **Bewaarde plekken** en je eigen positie volgen.
- **Offline**: wat je bekeek blijft bewaard, en je kan kaartgebieden en routegegevens vooraf downloaden.

## Code
- `MapStyle.kt` de volledige kaartstijl als MapLibre-JSON, `MapScreen.kt` de kaart en de brug naar Compose.
- `Tiles.kt` haalt, bewaart en downloadt tegels. De kaart vraagt alles aan `famo.tegels`; `Tiles` beslist of het van het toestel of van internet komt.
- `Contours.kt` tekent hoogtelijnen op het toestel uit hoogtetegels.
- `Route.kt` leest een route van BRouter, `Guide.kt` volgt ze en beslist wat er gezegd wordt (zonder Android, dus volledig getest), `Names.kt` haalt straatnamen uit de kaarttegels.
- `Router.kt` rekent op het toestel of online en downloadt streken, `Nav.kt` is de dienst die doorloopt met het scherm uit, `Speaker.kt` de Vlaamse stem, `Plan.kt` de schermen.
- `brouter/` is de ongewijzigde broncode van BRouter 1.7.11 (MIT).
- `Transit.kt` vraagt en leest reizen en vertrektijden van Transitous, `Journeys.kt` toont ze.
- `Live.kt` leest de live bestanden (GTFS-Realtime) van De Lijn, TEC, Nederlandse vervoerders, SNCF en Rijsel. `Direct.kt` legt ze over de tijden van Transitous, dat als back-up dient. De Lijn en TEC mogen zonder sleutel een honderdtal keer per dag bevraagd worden; de app telt mee. MIVB, DB, Parijs en Luxemburg geven hun gegevens enkel met een persoonlijke sleutel; daar blijft Transitous de bron.
- `Perrons.kt` haalt sporen en live vertraging van NMBS-treinen bij iRail, want Transitous mist de meeste.
- `Trains.kt` berekent waar een trein is, `Tracker.kt` houdt ze bij, `GoVolta.kt` kent de dienstregeling van GoVolta (ingebouwd, met de tijden en vertraging van de dag uit de Nederlandse open data via Transitous, en in België van iRail).
- `Nodes.kt` is de graaf van fietsknooppunten. `tools/knopen.sh` haalt ze uit OpenStreetMap.
- `Places.kt` zoeken en bewaren, `App.kt` de schermen, `Theme.kt` en `Glass.kt` de vormgeving (overgenomen van TCS Shift).
- `tools/spoor.sh` en `tools/spoor.py` bouwen de spoorkaart uit OpenStreetMap, `tools/knopen.sh` en `tools/knopen.py` de fietsknooppunten.

De kaart tekent in een `TextureView` (`textureMode`). Met de standaard `SurfaceView` kan het glas de kaart niet breken.

## Bronnen
OpenStreetMap (ODbL), OpenFreeMap en OpenMapTiles, Terrain Tiles op AWS, Digitaal Vlaanderen, Service public de Wallonie, PDOK, IGN, Sentinel-2 cloudless van EOX (CC BY-NC-SA 4.0), Transitous, iRail, Belgian Mobility, OpenOV, SNCF en ilévia (via transport.data.gouv.fr, ODbL), BRouter. De tegels van OpenRailwayMap zelf zijn enkel toegankelijk voor sites die zij goedkeuren; daarom maakt Famo Maps een eigen spoorlaag, met hun kleuren.

Sentinel-2 cloudless en Transitous zijn enkel voor niet-commercieel gebruik.

## Bouwen
Android 8.0+ (API 26). Het volledige glaseffect vraagt Android 13 of hoger. JDK 21, Android SDK 36, Gradle 9.3.0:

```bash
tools/spoor.sh   # één keer, downloadt ongeveer 11 GB; vraagt osmium-tool en tippecanoe
tools/knopen.sh  # idem, vraagt ook het Python-pakket osmium
gradle :app:testDebugUnitTest :app:assembleDebug
```

GitHub Actions doet dit bij elke push en zet de APK bij **Releases → Testversie**. Zonder die bestanden bouwt en werkt de app ook, maar zonder spoorlaag en knooppunten. Voor een emulator: `gradle -Pemulator :app:assembleDebug`.

Alle builds gebruiken dezelfde debug-sleutel, zodat een nieuwe versie over de oude geïnstalleerd kan worden.

## Licentie
Apache 2.0, zie `LICENSE`. Code van derden: `third_party`.
