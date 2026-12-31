# Famo Maps

Native Android-app met kaart, fiets- en wandelnavigatie, openbaar vervoer en treinen, op basis van OpenStreetMap. In het Nederlands (België), met Liquid Glass, het groen van Organic Maps en kaartkleuren naar Google Maps.

## Wat er nu in zit (0.1)
- **Kaart** in licht en donker, met drie soorten: gewoon, topografisch (reliëf en hoogtelijnen) en satelliet.
- **Spoorweglaag** bovenop elke kaart: infrastructuur, snelheid, elektrificatie en seinen, voor België, Nederland, Luxemburg, Duitsland en Frankrijk. Zit volledig in de app en werkt dus altijd offline.
- **Zoeken** naar plaatsen, adressen en haltes. Met de spoorlaag aan ook op spoorafkorting, zoals `FGSP`.
- **Eigen positie** volgen, met of zonder meedraaiende kaart.
- **Bewaarde plekken.**
- **Offline**: wat je bekeek blijft bewaard, en je kan een gebied vooraf downloaden.

## Nog te bouwen
1. Fiets- en wandelroutes met gesproken navigatie, ook offline (BRouter)
2. Openbaar vervoer in België, Nederland, Duitsland en Frankrijk (Transitous)
3. Treinen volgen: berekende positie uit dienstregeling en vertraging

## Code
- `MapStyle.kt` de volledige kaartstijl als MapLibre-JSON, `MapScreen.kt` de kaart en de brug naar Compose.
- `Tiles.kt` haalt, bewaart en downloadt tegels. De kaart vraagt alles aan `famo.tegels`; `Tiles` beslist of het van het toestel of van internet komt.
- `Contours.kt` tekent hoogtelijnen op het toestel uit hoogtetegels.
- `Places.kt` zoeken en bewaren, `App.kt` de schermen, `Theme.kt` en `Glass.kt` de vormgeving (overgenomen van TCS Shift).
- `tools/spoor.sh` en `tools/spoor.py` bouwen de spoorkaart uit OpenStreetMap.

De kaart tekent in een `TextureView` (`textureMode`). Met de standaard `SurfaceView` kan het glas de kaart niet breken.

## Bronnen
OpenStreetMap (ODbL), OpenFreeMap en OpenMapTiles, Terrain Tiles op AWS, Digitaal Vlaanderen, Service public de Wallonie, PDOK, IGN, Sentinel-2 cloudless van EOX (CC BY-NC-SA 4.0), Transitous. De tegels van OpenRailwayMap zelf zijn enkel toegankelijk voor sites die zij goedkeuren; daarom maakt Famo Maps een eigen spoorlaag, met hun kleuren.

Sentinel-2 cloudless en Transitous zijn enkel voor niet-commercieel gebruik.

## Bouwen
Android 8.0+ (API 26). Het volledige glaseffect vraagt Android 13 of hoger. JDK 21, Android SDK 36, Gradle 9.3.0:

```bash
tools/spoor.sh   # één keer, downloadt ongeveer 11 GB; vraagt osmium-tool en tippecanoe
gradle :app:testDebugUnitTest :app:assembleDebug
```

GitHub Actions doet dit bij elke push en zet de APK bij **Releases → Testversie**. Zonder `spoor.pmtiles` bouwt en werkt de app ook, maar zonder spoorlaag. Voor een emulator: `gradle -Pemulator :app:assembleDebug`.

Alle builds gebruiken dezelfde debug-sleutel, zodat een nieuwe versie over de oude geïnstalleerd kan worden.

## Licentie
Apache 2.0, zie `LICENSE`. Code van derden: `third_party`.
