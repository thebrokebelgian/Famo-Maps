<img src="tools/logo/famo.png" width="120" alt="Logo van Famo Maps">

# Famo Maps

Native Android-app met kaart, fiets- en wandelnavigatie, openbaar vervoer en treinen, op basis van OpenStreetMap. In het Nederlands (België), met Liquid Glass, hemelblauwe knoppen en de kaartkleuren van MapTilers open stijl OSM Bright.

## Wat er nu in zit (0.8)
- **Kaart** in licht en donker, met drie soorten: gewoon, topografisch (reliëfschaduw en hoogtelijnen, elk apart te kiezen) en satelliet.
- **Fiets- en wandelroutes** met keuze uit meerdere varianten, soorten wegen, drukke stukken en hoogteprofiel. Berekend op het toestel als de streek gedownload is, anders online.
- **Fietsknooppunten**: route langs het knooppuntennetwerk, automatisch of door zelf knopen aan te tikken. De stem brengt je met gewone aanwijzingen naar het eerste knooppunt en zegt daarna enkel nog, vlak voor elk knooppunt, naar welk je verder rijdt. Werkt offline.
- **Kaartlagen** in een paneel onderaan, met de kaart zichtbaar erboven: fietslaag (knooppunten, fietspaden, deelfietsen), auto (files en meldingen), openbaar vervoer (trein met de rijdende treinen, tram, bus, en het veer en de waterbus in Antwerpen), zaken en plekken. Elk onderdeel is apart aan te klikken.
- **OV-laag** met de lijnen, lijnnummers en haltes van trein, tram en bus in België, Nederland, Luxemburg, Duitsland en Frankrijk. Metro staat bij tram. Tik op een halte voor de lijnen en de vertrektijden. Zit in de app en werkt dus ook offline; enkel de vertrektijden hebben internet nodig.
- **Namen in Latijns schrift**, overal ter wereld: de naam in ons schrift uit OpenStreetMap als die er is, anders omgezet. Chinese tekens zonder Engelse naam krijgen hun Chinese uitspraak, ook in Japan; Arabisch en Hebreeuws missen de klinkers die ze zelf niet schrijven.
- **Autocars naar de luchthaven**: Flibco (Charleroi met Brussel, Gent, Brugge, Antwerpen, Breda, Luik, Maastricht, Aarlen, Luxemburg, Bergen en Rijsel, en ook Lille, Weeze en Frankfurt-Hahn) en de Airport Express van De Decker-Van Riet (Antwerpen naar Zaventem). Op de kaart, met vertrekuren en in de reisplanner, ook samen met de trein.
- **Kaart draaien** met twee vingers kan altijd. De pijl met de N wisselt tussen noorden boven en je rij- of wandelrichting, het vizier centreert.
- **Autolaag**: wegen gekleurd naar hoe vlot het verkeer gaat, per rijrichting, met ongevallen, hindernissen, werken en afsluitingen. Gemeten in Vlaanderen en Nederland, en gemelde files op de Duitse snelwegen.
- **3D-kaart**: gebouwen in hoogte op elke kaart, met een schuine blik. Aan en uit met de kubus rechts op de kaart.
- **Deelfietsen**, als onderdeel van de fietslaag: Velo Antwerpen, Villo!, Blue-bike, vel'OH!, V'lille, Vélib' en systemen in Duitsland en Noord-Frankrijk, met het live aantal fietsen. Tik op een station voor de vrije plaatsen, als de uitbater die doorgeeft. Heeft internet nodig.
- **Zaken en plekken** uit OpenStreetMap: eten en drinken, winkels, bedrijven en vrije tijd. Tik op een zaak voor openingsuren, adres, telefoon en website (via Nominatim). Zijn er geen uren bekend, dan zoekt een knop ze in je browser op met Qwant.
- **Navigatie** die meteen start, ook als gps nog zoekt, met gesproken aanwijzingen in het Vlaams (`nl-BE`, nooit een Nederlandse stem), straatnamen, herberekenen en een melding op het vergrendelscherm. Loopt door met het scherm uit.
- **Openbaar vervoer** in België, Nederland, Duitsland en Frankrijk: trein, tram, metro, bus en autocar, met overstappen, perrons en vertragingen waar de vervoerder die deelt. Ook met de fiets naar de halte. Vertrektijden per halte. De app begeleidt je door de hele reis: naar de halte, instappen, uitstappen en overstappen, met stem, en ook op de klok als er geen gps is. Heeft internet nodig.
- **Android Auto**: navigeren met de auto op het scherm van je wagen, met je bewaarde plekken, zoeken, inspreken en live verkeer. Fietsen, wandelen en openbaar vervoer blijven op de telefoon. Werkt in een echte auto pas via Google Play, zie hieronder.
- **DeWaterbus en het Sint-Annaveer** in Antwerpen: aanlegplaatsen op de kaart en in het zoeken, vertrektijden, alle haltes per afvaart, en in de reisplanner (één boot, zonder overstap op tram of bus). De dienstregeling zit in de app en is niet live.
- **Rijdende treinen** op de kaart, als onderdeel van de OV-laag, met vertraging waar die gekend is: NMBS, NS, SNCF, DB, Eurostar, European Sleeper, GoVolta en andere. Van CFL is enkel de dienstregeling open. De plaats is berekend uit de tijden en de vertraging. Zoek een trein op nummer en laat de kaart meerijden.
- **Updates** vanuit de app: ze kijkt op GitHub of er een nieuwe uitgave is, controleert de download en laat Android ze installeren. Testversies kan je er bij Instellingen bij nemen.
- **Zoeken** naar plaatsen, adressen en haltes, getypt of ingesproken.
- **Bewaarde plekken** en je eigen positie volgen.
- **Offline**: wat je bekeek blijft bewaard, en je kan kaartgebieden en routegegevens vooraf downloaden.

## Code
- `MapStyle.kt` de volledige kaartstijl als MapLibre-JSON, `MapScreen.kt` de kaart en de brug naar Compose.
- `Tiles.kt` haalt, bewaart en downloadt tegels. De kaart vraagt alles aan `famo.tegels`; `Tiles` beslist of het van het toestel of van internet komt.
- `Layers.kt` beschrijft wat de kaart toont (`Look`) en lagen met onderdelen (`Pick`). `MapStyle.visible` beslist op één plek wat zichtbaar is.
- `Heights.kt` leest hoogtetegels. `Contours.kt` maakt er hoogtelijnen van, `Shade.kt` reliëfschaduw met de formule van Organic Maps (licht uit het noordwesten, 45°).
- `Route.kt` leest een route van BRouter, `Guide.kt` volgt ze en beslist wat er gezegd wordt (zonder Android, dus volledig getest), `Names.kt` haalt straatnamen uit de kaarttegels.
- `Router.kt` rekent op het toestel of online en downloadt streken, `Nav.kt` is de dienst die doorloopt met het scherm uit, `Speaker.kt` de Vlaamse stem, `Plan.kt` de schermen.
- `Updates.kt` zoekt en installeert nieuwe versies. Bij een uitgave moet de tag de versie zijn (`v1.2`), met één APK erbij. Bij testversies schrijft de werkstroom versie en nummer in de tekst.
- `brouter/` is de ongewijzigde broncode van BRouter 1.7.11 (MIT).
- `Transit.kt` vraagt en leest reizen en vertrektijden van Transitous, `Journeys.kt` toont ze.
- `Trip.kt` begeleidt je door een reis met het openbaar vervoer (zonder Android, dus volledig getest), `TripViews.kt` toont de stappen.
- `Car.kt` zijn de schermen voor Android Auto, `CarMap.kt` tekent er de kaart, `Hearing.kt` doet het inspreken. `Tools.kt` houdt bij wat telefoon en auto delen.
- `Coaches.kt` kent de autocars van Flibco en de Airport Express en combineert ze met trein, tram en bus. De uren komen van `tools/autocar.py`.
- `Flow.kt` is de autolaag. `wegen.bin` (van `tools/wegen.sh`) zegt welk stuk weg bij welk meetpunt hoort.
- `Sites.kt` kent de officiële dienstregeling van vervoerders, voor ritten zonder live gegevens.
- `Rails.kt` zoekt een weg over het spoor als de bron voor een trein enkel een rechte lijn geeft, met `rails.bin` van `tools/uitstap.sh`.
- `Live.kt` leest de live bestanden (GTFS-Realtime) van De Lijn, TEC, Nederlandse vervoerders, SNCF en Rijsel. `Direct.kt` legt ze over de tijden van Transitous, dat als back-up dient. De Lijn en TEC mogen zonder sleutel een honderdtal keer per dag bevraagd worden; de app telt mee. MIVB, DB, Parijs en Luxemburg geven hun gegevens enkel met een persoonlijke sleutel; daar blijft Transitous de bron.
- `Drive.kt` leest autoroutes van Valhalla (server van FOSSGIS). `Traffic.kt` legt er het live verkeer op: meldingen en gemeten snelheden in Vlaanderen (Verkeerscentrum, AWV) en Nederland (NDW), en de files op de Duitse snelwegen (Autobahn GmbH). `Roads.kt` haalt dat op en zoekt een weg rond de files. In Brussel, Wallonië en Frankrijk zijn er geen bruikbare open gegevens. `tools/meetnl.py` maakt de lijst van Nederlandse meetpunten.
- `Avoid.kt` kent wat je met de auto wil vermijden. De lage-emissiezones staan in `lez.json`, dat `tools/uitstap.sh` mee uit OpenStreetMap bouwt.
- `Boats.kt` kent DeWaterbus en het Sint-Annaveer uit `veren.json`. Verandert de dienstregeling, pas dan `tools/veren.py` aan en draai het opnieuw.
- `Exits.kt` zegt aan welke kant je uitstapt, met `uitstap.json` dat `tools/uitstap.sh` uit OpenStreetMap bouwt, voor dezelfde landen als de OV-laag.
- `Perrons.kt` haalt sporen en live vertraging van NMBS-treinen bij iRail, want Transitous mist de meeste.
- `Trains.kt` berekent waar een trein is, `Tracker.kt` houdt ze bij, `GoVolta.kt` kent de dienstregeling van GoVolta (ingebouwd, met de tijden en vertraging van de dag uit de Nederlandse open data via Transitous, en in België van iRail).
- `PlaceInfo.kt` vraagt bij een tik de gegevens van een plek op, `OpeningHours.kt` leest openingsuren.
- `BikeFeed.kt` leest de open gegevens over deelfietsen, `Bikes.kt` ververst ze zolang er stations in beeld zijn.
- `Nodes.kt` is de graaf van fietsknooppunten. `tools/knopen.sh` haalt ze uit OpenStreetMap.
- `Places.kt` zoeken en bewaren, `App.kt` de schermen, `Theme.kt` en `Glass.kt` de vormgeving (overgenomen van TCS Shift).
- `tools/knopen.sh` en `tools/knopen.py` de fietsknooppunten, `tools/ov.sh` en `tools/ov.py` de lijnen en haltes van het openbaar vervoer.

De kaart tekent in een `TextureView` (`textureMode`). Met de standaard `SurfaceView` kan het glas de kaart niet breken.

## Android Auto
De schermen voor Android Auto zitten in de app, maar in een echte auto toont Android Auto navigatie-apps enkel als ze uit een vertrouwde bron zoals Google Play komen. De ontwikkelaarsinstelling "Onbekende bronnen" geldt [volgens Google](https://developer.android.com/training/cars/testing) niet voor apps met de Android for Cars App Library, en dat is deze app. Met een APK van GitHub verschijnt Famo Maps dus normaal niet in de auto; daarvoor is een testkanaal van Google Play nodig.

## Bronnen
OpenStreetMap (ODbL), OpenFreeMap en OpenMapTiles, Terrain Tiles op AWS, Digitaal Vlaanderen, Service public de Wallonie, PDOK, IGN, Sentinel-2 cloudless van EOX (CC BY-NC-SA 4.0), Transitous, iRail, Belgian Mobility, OpenOV, SNCF en ilévia (via transport.data.gouv.fr, ODbL), BRouter.

Sentinel-2 cloudless en Transitous zijn enkel voor niet-commercieel gebruik.

## Bouwen
Android 8.0+ (API 26). Het volledige glaseffect vraagt Android 13 of hoger. JDK 21, Android SDK 36, Gradle 9.3.0:

```bash
tools/knopen.sh  # één keer; vraagt osmium-tool, tippecanoe en het Python-pakket osmium
tools/ov.sh      # ongeveer 11 GB, vraagt hetzelfde
gradle :app:testDebugUnitTest :app:assembleDebug
```

GitHub Actions doet dit bij elke push en zet de APK bij **Releases → Testversie**. Zonder die bestanden bouwt en werkt de app ook, maar zonder knooppunten en OV-laag. Voor een emulator: `gradle -Pemulator :app:assembleDebug`.

Uitgaven zijn release-builds, getekend met een geheime sleutel die als secret `TEKENSLEUTEL` bij GitHub staat (een PKCS12-bestand in base64). Zonder dat secret zet GitHub een debug-build klaar met de openbare `app/debug.keystore`; die is enkel om te testen. Een APK met de ene sleutel gaat niet over een APK met de andere: verwijder de app dan eerst. SHA-256 van het certificaat van de uitgaven: `100d8bcf35fe1532751a18244d8e0fd40d4809c57bb23dada957ca84bc75cd13`.

## Licentie
Apache 2.0, zie `LICENSE`. Code van derden: `third_party`.
