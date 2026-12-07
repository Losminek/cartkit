# Kontrola aktualizací aplikace (D28)

Release při vstupu do popředí kontroluje novou verzi. V Nastavení lze automatickou kontrolu
vypnout nebo kontrolu provést ručně. Od posledního dokončeného pokusu (včetně chyby) musí
pro automatickou kontrolu uplynout 24 hodin. Posun hodin zpět umožní další pokus.
Opuštění aplikace nebo vypnutí přepínače ruší probíhající dotaz. Ruční kontrola obchází
interval i vypínač. Při otočení obrazovky běžící kontrola pokračuje a nová aktivita ji
nespouští podruhé. Dev a debug provádějí jen ruční kontrolu. Pokud existuje soukromý
soubor `files/update-fixture.json`, ruční kontrola v těchto variantách zpracuje pouze tento soubor.

Po neúspěšné kontrole Nastavení zobrazí čas pokusu a údaj „nepodařilo se“. Poslední známá
nabídka zůstává dostupná i po restartu, pokud uložený dokument znovu projde validací.
Úspěšná kontrola nahradí dokument i při stažení vydání z distribuce. Instalace nabídnuté
nebo novější verze a volba „Skrýt tuto verzi“ nabídku skryjí.

## Smlouva pro vydání 12 a web

Vydání přiloží k release soubor `latest.json`. Web zpřístupní totožné bajty na
`<cartkitWebBase>/latest.json`. Základ webu definuje `cartkitWebBase` v kořenovém
`gradle.properties`. Android z něj generuje `BuildConfig.CARTKIT_WEB_BASE`.
Záložní adresa je `https://github.com/Losminek/cartkit/releases/latest/download/latest.json`.

```json
{
  "schema": 1,
  "versionName": "1.0.1",
  "versionCode": 10001,
  "minSdk": 29,
  "pageUrl": "https://www.daniel.losak.cz/cartkit",
  "apkUrl": "https://github.com/Losminek/cartkit/releases/download/v1.0.1/cartkit-1.0.1.apk",
  "certSha256": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
  "released": "2026-12-05",
  "notes": {"cs": "Oprava zobrazení karet.", "en": "Fixes the card display."}
}
```

Otisk v ukázce je smyšlený. `publish.yml` v zadání 12 musí porovnat povinné
`certSha256` se SHA-256 DER podepisujícího certifikátu skutečně vydaného APK.

| Pole | Smlouva schématu 1 |
|---|---|
| `schema` | Povinné celé číslo 1. |
| `versionName`, `versionCode` | Povinný řetězec X.Y.Z bez úvodních nul a kladné celé číslo X × 10000 + Y × 100 + Z. X je 0–20000, Y a Z 0–99. |
| `minSdk` | Povinné celé číslo v rozsahu 1–1000. |
| `pageUrl` | Přesně `https://www.daniel.losak.cz/cartkit`, včetně cesty, bez koncového lomítka, query či fragmentu. |
| `apkUrl` | HTTPS cesta pod `github.com/Losminek/cartkit/releases/download/`. Aspoň jeden z obou odkazů je povinný. Oba přítomné musí být platné. |
| `certSha256`, `sha256` | Povinný otisk certifikátu, volitelný otisk APK. Řetězce s 64 hexadecimálními číslicemi, případně 32 hexadecimálních dvojic oddělených dvojtečkou. |
| `released` | Volitelný řetězec ve formátu YYYY-MM-DD. |
| `notes` | Volitelný objekt s českým (`cs`) nebo anglickým (`en`) textem, případně oběma. Jiný klíč uvnitř `notes` (např. `sk`) celý dokument odmítne, nový jazyk proto potřebuje nové schéma. Generátor vydá nejvýše 500 znaků na jazyk. Aplikace delší poznámku zkrátí na 499 znaků a „…“. Řídicí nebo směrový znak Unicode (Bidi_Control) kdekoli v poznámce odmítne celý dokument. |

Čtečka kontroluje UTF-8, syntaxi JSON, jedinečnost klíčů, velikost po dekompresi (nejvýše
16 KiB) a zanoření (nejvýše 16 objektů či polí včetně kořene). Další klíče v kořenovém
objektu ignoruje. Neplatný dokument ze sítě znamená chybu zdroje.

Nabídka potřebuje vyšší číslo verze, podporovaný Android, verzi odlišnou od skryté a shodu
s jediným aktuálním podepisujícím certifikátem instalace. Neshoda certifikátu u platného
dokumentu ukončuje kontrolu úspěšně. Odznak v navigaci a karta v Nastavení se zobrazí jen
při nabídce. „Stáhnout“ otevře ověřený odkaz na stránku, případně přímo na soubor v release,
v prohlížeči. „Skrýt tuto verzi“ se vztahuje pouze na její číslo.
