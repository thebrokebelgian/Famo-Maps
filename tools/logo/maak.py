#!/usr/bin/env python3
"""Tekent het logo van Famo Maps en zet het om in de lagen van het app-icoon. Nodig: google-chrome en Pillow.

Uitvoer: app/src/main/res/drawable-xxxhdpi/ic_ground.png en ic_front.png (432 px, 108 dp) en docs-beeld tools/logo/famo.png.
"""
import io, os, subprocess, sys, tempfile
from PIL import Image

# Het vierkant van het logo ligt van 5 tot 1421 en van 34 tot 1450; daarrond komt de rand die Android per toestel wegsnijdt.
CX, CY, SIDE = 713, 742, 1416
FULL = SIDE * 108 / 70

SKY = "M-400-400H1850V900H-400Z"
CITY = ("M-400 452L18 440L140 432L175 395H218L248 432L273 434L277 360Q305 337 331 303Q356 340 380 362L386 437L712 440L776 450L858 446L864 385Q898 378 931 384L935 458H998L1002 398Q1040 388 1080 396Q1090 420 1096 425"
        "Q1108 410 1112 390L1116 270L1138 245Q1155 200 1161 160Q1168 205 1185 245L1203 270L1208 395Q1225 410 1243 400L1247 345Q1290 332 1340 338L1343 414L1408 416L1850 420V900H-400Z")
BLUE = "M-400 660C-250 590-110 548 18 524C160 500 270 510 400 545C540 582 680 640 800 700L860 1100L-400 1500Z"
TEAL = "M-400 1400C-250 1290-110 1200 18 1140C190 1052 380 992 585 985L900 960L900 1200L500 1850H-400Z"
GREEN = "M760 735C960 615 1180 535 1408 495C1560 470 1700 455 1850 448V1100L900 1100L600 870Z"
LIME = "M900 1040C1060 965 1230 920 1408 910C1560 902 1700 900 1850 900V1850H1100L760 1120Z"
LAWN = "M770 1120C890 1220 980 1350 1038 1480C1090 1600 1130 1720 1160 1850H380L420 1200Z"
ROAD = ("M712 745C620 785 532 790 532 852C532 920 640 925 720 948C790 966 832 975 832 1003C832 1060 740 1080 640 1106C420 1165 262 1250 262 1400C262 1560 300 1700 340 1850H760"
        "C640 1700 474 1540 474 1352C480 1220 640 1190 770 1152C870 1125 943 1090 943 1005C943 900 830 895 740 882C670 870 630 865 630 846C630 810 740 785 800 748C980 640 1190 560 1408 512C1560 482 1700 470 1850 462"
        "V446C1700 452 1560 466 1408 490C1180 535 960 615 774 718V176a31 31 0 0 0-62 0Z")
SIGNS = ["M790 212H968Q982 212 991 221L1024 256Q1033 268 1024 281L991 316Q982 326 968 326H790Z",
         "M698 270H518Q506 270 497 279L462 314Q452 326 462 339L497 374Q506 383 518 383H698Z",
         "M698 417H520Q508 417 499 426L465 460Q455 472 465 485L499 519Q508 528 520 528H698Z"]
TRAIN = ("M240 627H326Q386 627 389 690L393 815Q393 873 335 873H231Q173 873 173 815L177 690Q182 627 240 627Z"
         "M236 663Q212 663 212 688L209 733Q209 756 232 756H335Q358 756 358 733L354 688Q353 663 330 663Z"
         "M227 796a21 21 0 1 0 .1 0ZM339 796a21 21 0 1 0 .1 0Z")
RAILS = "M206 868L108 1002M358 868L434 972M192 926H374"
BIKE = ("M1016 766a62 62 0 1 0 .1 0ZM1243 766a62 62 0 1 0 .1 0ZM1018 828L1082 738L1126 830H1018M1082 738L1186 734L1126 830M1054 708H1072L1086 742M1150 686H1198M1174 690L1243 828")
WALK = ("M1160 1020a32 32 0 1 0 .1 0Z", "M1140 1100L1076 1140L1066 1194M1166 1100L1190 1168L1236 1192M1124 1210L1108 1262L1056 1334M1146 1206L1194 1262L1216 1334", "M1118 1108Q1150 1084 1176 1108Q1172 1160 1164 1206L1150 1240H1112L1106 1222Q1120 1160 1118 1108Z")


def glass(d, fill, rim="url(#rim)", shadow=.34, w=10, rule="evenodd"):
    """Een plaat glas: een zachte schaduw eronder, een lichte rand langs de binnenkant en een tweede, flauwere weerkaatsing."""
    n = glass.n = getattr(glass, "n", 0) + 1
    return (f'<path d="{d}" fill-rule="{rule}" fill="#00306b" opacity="{shadow}" filter="url(#soft)" transform="translate(0 16)"/>'
            f'<clipPath id="c{n}"><path d="{d}" clip-rule="{rule}"/></clipPath><path d="{d}" fill-rule="{rule}" fill="{fill}"/>'
            f'<g clip-path="url(#c{n})"><path d="{d}" fill="none" stroke="#fff" stroke-opacity=".38" stroke-width="{w * 5}" filter="url(#mist)"/>'
            f'<path d="{d}" fill="none" stroke="{rim}" stroke-width="{w * 2}"/></g>')


def lens(d, tint, w=9, blur="frost", shadow=.5, rule="nonzero"):
    """Dik helder glas: het landschap erachter schijnt vervormd door, met een felle rand bovenaan en een donkere onderaan."""
    n = glass.n = getattr(glass, "n", 0) + 1
    return (f'<path d="{d}" fill-rule="{rule}" fill="#00285c" opacity="{shadow}" filter="url(#soft)" transform="translate(0 20)"/>'
            f'<clipPath id="c{n}"><path d="{d}" clip-rule="{rule}"/></clipPath><g clip-path="url(#c{n})">'
            f'<g filter="url(#{blur})"><use href="#ground" transform="translate(-46 40) scale(1.04)"/></g><path d="{d}" fill="{tint}"/>'
            f'<path d="{d}" fill="none" stroke="#0a4f9e" stroke-opacity=".55" stroke-width="{w * 2.4}" filter="url(#thin)" transform="translate(-{w * .5} -{w * .7})"/>'
            f'<path d="{d}" fill="none" stroke="#fff" stroke-opacity=".8" stroke-width="{w * 4}" filter="url(#mist)" transform="translate({w * .8} {w})"/>'
            f'<path d="{d}" fill="none" stroke="#fff" stroke-width="{w * 1.5}"/></g>')


def line(d, w, color="url(#white)"):
    return (f'<g fill="none" stroke-linecap="round" stroke-linejoin="round"><path d="{d}" stroke="#00306b" stroke-opacity=".34" stroke-width="{w}" filter="url(#soft)" transform="translate(0 10)"/>'
            f'<path d="{d}" stroke="#fff" stroke-width="{w}"/><path d="{d}" stroke="{color}" stroke-width="{w - 9}"/></g>')


DEFS = '''<defs>
<linearGradient id="sky" gradientUnits="userSpaceOnUse" x1="0" y1="20" x2="0" y2="470"><stop offset="0" stop-color="#0a8dff"/><stop offset="1" stop-color="#62d0ff"/></linearGradient>
<linearGradient id="city" gradientUnits="userSpaceOnUse" x1="0" y1="160" x2="0" y2="760"><stop offset="0" stop-color="#1a9cfb" stop-opacity=".92"/><stop offset="1" stop-color="#0071de"/></linearGradient>
<linearGradient id="blue" gradientUnits="userSpaceOnUse" x1="250" y1="510" x2="330" y2="1120"><stop offset="0" stop-color="#1ea6ff"/><stop offset="1" stop-color="#0057c6"/></linearGradient>
<linearGradient id="teal" gradientUnits="userSpaceOnUse" x1="400" y1="980" x2="200" y2="1500"><stop offset="0" stop-color="#0fb0bd"/><stop offset="1" stop-color="#006f80"/></linearGradient>
<linearGradient id="green" gradientUnits="userSpaceOnUse" x1="1200" y1="500" x2="1050" y2="1020"><stop offset="0" stop-color="#6fe04a"/><stop offset="1" stop-color="#079149"/></linearGradient>
<linearGradient id="lime" gradientUnits="userSpaceOnUse" x1="1150" y1="910" x2="1250" y2="1480"><stop offset="0" stop-color="#86ee45"/><stop offset="1" stop-color="#2fa53f"/></linearGradient>
<linearGradient id="lawn" gradientUnits="userSpaceOnUse" x1="760" y1="1140" x2="700" y2="1480"><stop offset="0" stop-color="#4bcb4c"/><stop offset="1" stop-color="#078a43"/></linearGradient>
<linearGradient id="white" gradientUnits="userSpaceOnUse" x1="0" y1="140" x2="0" y2="1480"><stop offset="0" stop-color="#fff" stop-opacity=".97"/><stop offset="1" stop-color="#e9f6ff" stop-opacity=".97"/></linearGradient>
<linearGradient id="way" gradientUnits="userSpaceOnUse" x1="690" y1="170" x2="520" y2="1500"><stop offset="0" stop-color="#fff" stop-opacity=".93"/><stop offset=".45" stop-color="#fff" stop-opacity=".9"/><stop offset="1" stop-color="#fff" stop-opacity=".74"/></linearGradient>
<linearGradient id="pane" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#fff" stop-opacity=".9"/><stop offset=".46" stop-color="#fff" stop-opacity=".66"/><stop offset=".5" stop-color="#fff" stop-opacity=".42"/><stop offset="1" stop-color="#fff" stop-opacity=".62"/></linearGradient>
<linearGradient id="rim" x1="0" y1="0" x2=".35" y2="1"><stop offset="0" stop-color="#fff" stop-opacity=".95"/><stop offset=".45" stop-color="#fff" stop-opacity=".25"/><stop offset="1" stop-color="#fff" stop-opacity=".6"/></linearGradient>
<linearGradient id="hill" gradientUnits="userSpaceOnUse" x1="0" y1="0" x2="1420" y2="0"><stop offset="0" stop-color="#fff" stop-opacity=".75"/><stop offset=".5" stop-color="#fff" stop-opacity=".45"/><stop offset="1" stop-color="#fff" stop-opacity=".85"/></linearGradient>
<radialGradient id="shine" gradientUnits="userSpaceOnUse" cx="420" cy="-120" r="980"><stop offset="0" stop-color="#fff" stop-opacity=".55"/><stop offset=".6" stop-color="#fff" stop-opacity=".12"/><stop offset="1" stop-color="#fff" stop-opacity="0"/></radialGradient>
<filter id="soft" x="-30%" y="-30%" width="160%" height="160%"><feGaussianBlur stdDeviation="17"/></filter>
<filter id="thin" x="-10%" y="-10%" width="120%" height="120%"><feGaussianBlur stdDeviation="5"/></filter><filter id="frost" x="-5%" y="-5%" width="110%" height="110%"><feGaussianBlur stdDeviation="22"/><feColorMatrix type="saturate" values="1.5"/></filter>
<filter id="mist" x="-10%" y="-10%" width="120%" height="120%"><feGaussianBlur stdDeviation="13"/></filter></defs>'''

GROUND = (f'<path d="{SKY}" fill="url(#sky)"/><path d="{SKY}" fill="url(#shine)"/><path d="{CITY}" fill="url(#city)"/>'
          + glass(BLUE, "url(#blue)", "url(#hill)", .4, 13) + glass(TEAL, "url(#teal)", "url(#hill)", .4, 13)
          + glass(GREEN, "url(#green)", "url(#hill)", .36, 13) + glass(LIME, "url(#lime)", "url(#hill)", .36, 13) + glass(LAWN, "url(#lawn)", "url(#hill)", .3, 13))
FRONT = ("".join(lens(x, "url(#pane)", 9) for x in SIGNS) + lens(ROAD, "url(#way)", 9, shadow=.55)
         + line(RAILS, 27) + glass(TRAIN, "url(#white)", "#fff", .36, 5)
         + line(BIKE, 24) + line(WALK[1], 32) + glass(WALK[2], "#fff", "#fff", 0, 5) + glass(WALK[0], "url(#white)", "#fff", .3, 5))


def svg(body, side):
    return f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="{CX - side / 2} {CY - side / 2} {side} {side}" width="100%" height="100%">{DEFS}<defs><g id="ground">{GROUND}</g></defs>{body}</svg>'


def draw(body, side, px):
    with tempfile.TemporaryDirectory() as t:
        open(t + "/a.html", "w").write(f'<body style="margin:0;background:transparent;width:{px}px;height:{px}px">{svg(body, side)}</body>')
        subprocess.run(["google-chrome", "--headless=new", "--no-sandbox", "--disable-gpu", "--hide-scrollbars", "--default-background-color=00000000", f"--window-size={px},{px + 200}", f"--screenshot={t}/a.png", f"file://{t}/a.html"], check=True, capture_output=True)
        return Image.open(t + "/a.png").convert("RGBA").crop((0, 0, px, px))


if __name__ == "__main__":
    out = "app/src/main/res/drawable-xxxhdpi"; os.makedirs(out, exist_ok=True)
    for name, body in (("ic_ground", GROUND), ("ic_front", FRONT)):
        draw(body, FULL, 1728).resize((432, 432), Image.LANCZOS).save(f"{out}/{name}.png", optimize=True)
    a, b = CX - SIDE / 2, CY - SIDE / 2
    square = f'x="{a}" y="{b}" width="{SIDE}" height="{SIDE}" rx="330"'
    whole = (f'<clipPath id="q"><rect {square}/></clipPath><g clip-path="url(#q)">{GROUND}{FRONT}'
             f'<rect {square} fill="none" stroke="#fff" stroke-opacity=".3" stroke-width="34" filter="url(#mist)"/><rect {square} fill="none" stroke="url(#rim)" stroke-width="14"/></g>')
    draw(whole, SIDE, 1024).resize((512, 512), Image.LANCZOS).save("tools/logo/famo.png", optimize=True)
