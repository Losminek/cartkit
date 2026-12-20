# Funkce: letáky

Z letáku lze přidat položku do seznamu nebo nad dostupnými daty hledat hlídané výrazy.

## 1. Co uživatel dělá

Záložka Letáky seskupuje aktuální a příští letáky podle řetězce. Detail karty ukáže nejvýše tři
a odkaz na celý seznam. Obě obrazovky nejprve zobrazí dostupná místní data. Stejnou obnovu vyvolá i otevření detailu přes `OPEN_CARD` ze zkratky či widgetu nebo přes
`OPEN_QUICK_CARD` z QS dlaždice, pokud se otevře podporovaná karta. Platí to i při studeném startu. Samotné spuštění aplikace, přehled karet, seznamy a Nastavení
obnovu nevyvolají. Síťová práce končí při opuštění obrazovky nebo zastavení aktivity.

| Spouštěč nebo výsledek | Kdy může aplikace znovu požádat o seznam (D33) |
|---|---|
| Otevření záložky nebo detailu podporované karty | Před první obnovou proběhne splatná kontrola receptů (§4). Po úspěchu příští automatická obnova nejdřív za 24 h pro dvojici `(chainId, branchId)`. |
| Tažení dolů nebo změna prodejny | Ruční obnova smí obejít 24 h. Pro všechny prodejny téhož řetězce platí rozestup 15 min od kontaktu i při automatické obnově. Souběžné volání sdílí rozběhnutou obnovu řetězce. |
| Selhání před spojením | Další automatický i ruční pokus nejdřív za 5 min. |
| Selhání po kontaktu | Automaticky za 1 h, při dalším selhání za 4 h, poté za 24 h. Úspěch řadu selhání ukončí. |
| HTTP 429 nebo 503 u seznamu, akcí, stránek, podkladu či vrstvy | `Retry-After` v sekundách nebo jako HTTP datum platí pro celý řetězec včetně ručních pokusů, nejdéle 24 h. Bez použitelné hlavičky platí odstup po selhání. |

Obnova načítá seznam přes `listCurrent` a při úspěchu v popředí může stáhnout dostupné obálky (§5). Až otevření letáku načte popis stránek přes `pages`.
Pokud zatím žádné stránky nemá, může otevření zopakovat pokus za 5 min po selhání před kontaktem,
jinak za 15 min, případně později podle zákazu serveru. Po úspěchu se seznam stránek znovu načítá
jen po HTTP 403/404 u obrázku a s rozestupem alespoň 15 min. Prohlížeč stahuje obrázek zobrazené
stránky. „Zkusit znovu“ opakuje jen obrázek, nejvýš jednou za 30 s.

Leták lze listovat přes celou obrazovku, přejít na číslo stránky a přiblížit ji dvěma prsty
nebo dvojklepnutím až 5×. Při zvětšení tah posouvá obrázek. Návrat z webu i otočení zachová
stránku. Při chybě nabídne aplikace „Otevřít leták na webu“ s adresou z aktivního katalogu.

V přehledu i pod kartou mají Albert, Tesco a dm akce „Otevřít web“ a „Přidat ze snímku“.
U dm vede webový odkaz přímo na výprodej. V záložce Letáky jsou tyto obchody
v části „Jen na webu“, pokud k nim má uživatel kartu. Chybí-li recept v aktivní sadě,
aplikace nabídne web řetězce a v diagnostice ukáže číslo vydání.
U všech deseti známých řetězců může katalog nabídnout také „Otevřít na Kupi.cz“.
Klepnutí předá stránku akcí externímu prohlížeči. Přepínač v Nastavení → Letáky
je ve výchozím stavu zapnutý.

### Nové letáky a hledání

Odznak „Nový“ na obálce zmizí po otevření prohlížeče z přehledu, z Hlídání nebo z položky seznamu.
Při prvním použití jsou uložené letáky tiše označené jako viděné. První úspěšná obnova
po zapnutí řetězce nebo volbě jiné prodejny také založí výchozí stav. Počítá se i úspěšný prázdný
seznam a publikace z Hlídání. Vyčištění mezipaměti výchozí stav zachová.

Lupa v záložce prohledá názvy uložených položek a text stažených stránek vybraných řetězců
a prodejen. Počítadlo zahrnuje všechny platné nabízené letáky s receptem, včetně obrázkových.
První číslo udává počet letáků s použitelným textem i při nulové shodě. Hledání používá stejná
pravidla pro slova a diakritiku jako Hlídání a ukáže nejvýše 60 výsledků. Klepnutí otevře
stránku běžným prohlížečem podle D33. Otevřené hledání přebírá také nově uložený text.
Při změně prodejny nebo dne vyřadí výsledky mimo aktuální výběr. Výraz se uloží teprve klepnutím na „Hlídat tento výraz“.

## 2. Vrstvy dat (D5)

| Vrstva | Co dává | Kde |
|---|---|---|
| 1 – stránky | obrázky stránek | sedm řetězců s letákem v aplikaci |
| 2 – položky | název, cena, původní cena, jednotka, oblast na stránce | Lidl a Rossmann, bez souřadnic také Globus |
| 3 – OCR | text z vybrané oblasti | vždy, nad vrstvou 1 |

Billa zobrazuje stránky a jejich text. Cache zůstává v telefonu. Pro Billu i Penny
zakazuje `NO_STRUCTURED_ITEMS` volání `items` ještě před síťovým požadavkem.
Penny nabízí čtyři velikosti obrázku stránky. Regionální letáky Billy a katalogy Premium,
Delikatesy a Dodavatelé jsou dostupné přes „Otevřít leták na webu“ v prohlížeči letáku.

## 3. Výběr řetězců

Nastavení → Letáky nabízí sedm řetězců (Lidl, Kaufland, Penny, Billa, Globus, Rossmann a Teta).
Výchozí výběr odpovídá řetězcům, ke kterým má uživatel kartu. Výslovný výběr se ukládá do místního DataStore.
Pod výběrem jsou odkazy na obchody, jejichž letáky se otevírají v prohlížeči.

Globus nabízí 21 prodejen včetně pěti Fresh. Uživatel v detailu karty nebo Nastavení vyhledá
název či město i bez diakritiky. Do výběru prodejny se řetězec vůbec neobnovuje. Po změně se
ukazují data nové prodejny a platí ruční rozestup celého řetězce. Pokud ID z aktivní sady zmizí,
aplikace zachová uložený název a vyzve k nové volbě.
Kaufland používá stejný výběr prodejny a bez volby se neobnovuje. Seznam v souboru
`kaufland-prodejny.json` je součástí sady. Parametr `store` obsahuje čtyřmístné číslo bez předpony CZ.

Katalogy prodejen Globusu a Kauflandu jsou ručně sestavené z veřejných stránek příslušných řetězců (D34).
CC0-1.0 se u těchto katalogů vztahuje pouze na faktické údaje o prodejně (ID, název a obec).

## 4. Recepty a podepsaná vydání (D14, D15)

Katalog obchodů v APK určuje ID, jména, aliasy, barvy a kategorie. Přibalený
`chains.json` obsahuje všech 40 ID. Podepsaná sada schématu 2 smí vynechat řetězec.
Neznámé nebo duplicitní ID způsobí odmítnutí celé sady. Volitelné pole `webUrl` je HTTPS
odkaz na povolený host letáku daného řetězce. `recipe` a `stores` odkazují na soubory JSON.
`kupiUrl` přijímá pouze `https://www.kupi.cz/slevy/<obchod>` s malými písmeny ASCII,
číslicemi a pomlčkou (1–40 znaků, bez query a fragmentu).

Volitelné `logo` odkazuje na soubor PNG nebo WebP uvedený v témže manifestu. Pole `logoUrl`
schéma 2 odmítá. JIP východočeská má barvu a iniciálu. Schéma 1 zůstává čitelné podle
původních pravidel pro všech deset ID, povinné `webUrl` a volitelné `logoUrl`.
Klient 1.0.2 starou URL kontroluje při validaci a zahodí ji.

Volitelné `stores` odkazuje na jeden soubor vydání, u Globusu `globus-prodejny.json`. Chybějící
pole nebo `null` znamená řetězec bez výběru prodejny. Odkaz smí mít jen řetězec s receptem.
Kořen souboru nese `schemaVersion: 1`, odpovídající `chain`, název parametru receptu `param`
(u Globusu `house`) a pole `stores` s 1–500 řádky. Každý obsahuje jedinečné `id`
(`^[A-Za-z0-9_-]{1,32}$`), `name` a `city`. Oba texty mají 1–80 znaků, jediný povolený bílý
znak je vnitřní mezera U+0020. Řídicí a směrové znaky, neznámá pole a duplicitní klíče JSON
odmítnou celou sadu. Seznam podléhá stejným pravidlům pro jméno, velikost, otisk a úplnost
jako recept. Aplikace čte prodejny lokálně a zvolené ID předá jako parametr receptu.

Billa při čtení teaseru vybere první neprázdný odkaz z `linkPage` a `linkUrl`.
Přesná cesta před query určuje jeden ze dvou CMS slugů, `letaky-billa` nebo
`akcni-letaky/letak-billa-klub`. Obnova přečte seznam, dvě CMS stránky a metadata
Velkého, Malého a klubového letáku. Duplicitní teaser se stejnou úspěšně zpracovanou cestou
využije už nalezené publikace. `listRequests: 6` zahrnuje i přesměrování a volitelné 404.
Otevření letáku načte zvlášť `spreads.json`. Smoke vyžaduje hlavní „Velký leták“ a alespoň jednu stránku.

| Konstrukce v gramatice 1 | Význam |
|---|---|
| K1 `find(path, field, equals, as)` | Vybere objekty se shodou řetězcového pole v pořadí dokumentu. Na shodě přeskočí potomky. |
| K2 `parse(path, as)` | Přečte JSON z řetězce na zadané cestě. |
| K3 `capture(after, pattern="json", as)` | Z textu `doc` přečte první objekt nebo pole bezprostředně za značkou a případnou mezerou. |
| K4 `dates(value)` | Přijímá i „[popisek bez číslic] od D. M. do D. M. [RRRR]“. |
| K5 `where.prefix`, `set.value`, `slug`, `pageBase` | Jeden nebo dva doslovné prefixy, výběr první neprázdné ze dvou šablon, poslední segment cesty a základ publikace bez koncového `/page/N`. |
| K6 `get.optional = 404` | Běžná 404 vynechá řádek a započítá jej do diagnostiky. Tělo se čte do zbývajícího rozpočtu, nejvýš 64 KiB. Ochranná výzva nebo překročení limitu ukončí fázi. |

Od verze 1.0 vyžaduje změna gramatiky nové `schemaVersion`. Volitelné kořenové pole
`listRequests` pro samostatný recept i vazbu omezuje seznam na 1–16 kontaktů, výchozí
hodnota je 16.
Volitelné pole `cover` v kroku `emit` fáze `list` přijímá šablonu URL nebo stejně jako `set.value` jednu až dvě alternativy. Autor je seřadí od nejmenší. Interpret vybere první platnou URL na hostu řetězce. Kaufland nabízí náhled na šířku 150 px a záložní `thumbnailUrl`. Síťová sada s tímto polem musí nastavit `minAppVersionCode` alespoň na `10100`. Ve veřejném vydání jsou obálky poprvé dostupné v CartKitu 1.2.0 (`10200`). Starší klient tak vyhodnotí kompatibilitu už z hlavičky sady. Příkazy `ReleaseCli manifest` a `verify` kontrolují minimum síťové sady podle konstanty `COVER_MIN_APP`. Přibalená sada v APK 1.2.0 má `keyId = "apk"` a ponechává minimum schématu 2 (10002), protože se dodává přímo s klientem, který obálkám rozumí.

Nová pole receptu lze vydat v síťové sadě pouze s `minAppVersionCode` první verze, která jim rozumí. Podle D44 má sada r2 s polem `cropVariant` schéma 2 a vyžaduje `minAppVersionCode = 10002` (CartKit 1.0.2). CartKit 1.0.1 odmítne sadu už při kontrole hlavičky a dál používá přibalené recepty.

### K7 – obrazový překryv stránky (D39)

Ve fázi `pages` může `emit` vedle `images` nebo `variants` přidat `overlay`.
Například `{"url":"{detail}/vrstva.png","value":"{priznak}","equals":"true"}` deklaruje
jednu vrstvu. Interpret vyhodnotí podmínku jako přesnou shodu textu. Pokud hodnota chybí
nebo se liší, vydá stránku bez vrstvy. Bez obou polí platí překryv pro každou stránku.
Recept dodává pouze data. Samotné složení zajišťuje aplikace.

U Penny příznak konkrétní strany přebíjí výchozí hodnotu v popisu letáku. Při prvním
zobrazení strany s vrstvou čte aplikace podklad a průhledné PNG s cenami, celkem dva
obrázkové požadavky před případnými přesměrováními. Strana s textem už v podkladu
potřebuje jeden požadavek. Uloženou složenou stránku lze znovu otevřít offline.

### Varianta stránky pro výřez

V kroku `pages.emit` je `cropVariant` volitelný statický klíč z mapy `images`. Validátor odmítne neexistující klíč. Lidl a Kaufland uvádějí pod klíčem `2400` URL z pole `zoom`. Společná šablona Publitas pro Billu a Rossmann vybírá `at2400`. Bez pole aplikace vybere nejvyšší kladný číselný popisek (také s prefixem `at`), ostatní popisky přeskočí. Pokud vhodná varianta chybí, použije zobrazenou stránku. Pro Penny s obrazovou vrstvou použije složenou stránku včetně cen.

Při listování platí dosavadní výběr podle šířky. Teprve potvrzený výřez v otevřeném prohlížeči může stáhnout větší obrázek, nejvýš jedním požadavkem na stejného hostitele, s limitem 8 MiB a pravidly D33. Opakované výřezy sdílejí cache podle URL varianty a řetězce. Výpadek sítě, blokace či chyba dekódování ponechá v panelu výřez ze zobrazené stránky.

### Formát vydání

Plochý adresář obsahuje `manifest.json`, `manifest.sig`, `chains.json` a soubory receptů, šablon, prodejen a případných log.
Manifest je UTF-8 JSON. Kořen má tato pole.

| Pole | Typ a význam |
|---|---|
| `format` | Celé číslo 1, verze formátu manifestu. |
| `sequence` | Celé číslo od 1 do maxima Long, vzestupné napříč klíči. Každé nové vydání dostane vlastní číslo. |
| `issuedAt` | Čas vydání v UTC podle RFC 3339, s `T` a koncovým `Z`. |
| `keyId` | Prvních osm bajtů SHA-256 z 32 B veřejného klíče, zapsaných 16 malými hex znaky. První výchozí sada používá `apk`. |
| `schemaVersion` | Verze schématu sady (1 nebo 2). Recepty uvnitř mají vlastní verzi gramatiky. |
| `minAppVersionCode` | Nejnižší podporovaný versionCode. Ve schématu 2 povinný a nejméně 10002 (1.0.2). Ve schématu 1 volitelný. |
| `files` | Pole objektů s povinnými poli `path` (řetězec), `size` (počet bajtů) a `sha256` (64 malých hex znaků). Zahrnuje povinný `chains.json`. |

Manifest má nejvýše 64 KiB. Jména jsou jedinečná. `manifest.json` a podpis leží mimo seznam.
Pro JSON platí `^[a-z0-9-]{1,48}\.json$`, nejvýše 64 souborů po 256 KiB a 2 MiB celkem.
Schéma 2 navíc dovoluje `^logo-[a-z0-9-]{1,40}\.(png|webp)$`, nejvýše 48 log po 64 KiB
a 3 MiB log celkem. Validátor kontroluje typ podle signatury, příponu a rozměry z hlavičky
(1–1024 px na obou osách).
Podpis je přesně 64 surových bajtů Ed25519
(PureEdDSA podle RFC 8032) nad původními bajty manifestu. Změna odsazení nebo posledního konce řádku
vyžaduje nový podpis.

### Ověření a načtení

1. Ověřit délku manifestu, podpisu a konfiguraci nejvýše čtyř 32bajtových veřejných klíčů.
2. Vyzkoušet podpis proti důvěryhodným klíčům z APK. Klíče označené za revokované se zkoušejí nakonec pro diagnostiku.
3. Striktně přečíst manifest včetně položek seznamu. Neznámá či chybějící povinná pole, chybné typy a duplicitní klíče způsobí odmítnutí.
4. Porovnat `keyId` s klíčem, kterým prošel podpis.
5. Ověřit formát, verzi gramatiky a požadavek na verzi aplikace.
6. Zkontrolovat UTC datum vydání.
7. Porovnat `sequence` a otisk manifestu s nejvyšším přijatým vydáním. Vydání nejvýše rovné APK a vydání pod hranicí se odmítnou. Stejné vydání s jiným otiskem je equivokace. Identický aktivní manifest nevyvolá zápis. Při obnově po poškození obsahu lze identický manifest přijmout znovu.
8. Ověřit cesty a limity. Shodnou cestu, délku i SHA-256 z aktivní ověřené generace včetně APK lze převzít lokálně. Zbytek klient stáhne z vydání připnutého na tag. Nad výslednými bajty znovu ověří úplnost, délky a všechny otisky.
9. Ověřit všechny recepty, šablony ve spojení s jejich řetězci a katalog podle verze schématu a hlavičky log.
10. Připravit celé nové vydání a atomicky je zpřístupnit.
11. Po přepnutí dokončit samostatný soubor `accepted` mimo adresáře generací. Obsahuje
    `sequence`, SHA-256 manifestu a `issuedAt`.

Souborové úložiště pod zámkem zapíše a synchronizuje obsah i potvrzení v `pending`, poté
synchronizuje kořen adresáře. Stejné potvrzení připraví mimo generaci přes dočasný soubor,
atomické přejmenování na `accepted.next` a další synchronizaci kořene. Dokud existuje
`pending`, toto připravené vydání se do hranice nezapočítá. Atomické přejmenování
`pending` na `published-N` současně aktivuje sadu a odstraní jméno `pending`.
Od této chvíle je `accepted.next` dokladem přijetí i při ztrátě celé nové generace.
Po synchronizaci kořene se atomicky přejmenuje na `accepted` a kořen se znovu synchronizuje.
Před dalším použitím jména `pending` úložiště pod stejným zámkem vypořádá předchozí zápis.
Pokud první synchronizace po zveřejnění selže, zkusí ji ještě jednou. Volající dostane
úspěch s diagnostikou `STORAGE`, protože nová generace je již viditelná. Při trvající
chybě synchronizace nelze zaručit, že poslední přejmenování přežije výpadek napájení.

Prvních sedm kroků lze provést jen s obálkou a dosavadním stavem. Výsledkem je odmítnutí,
aktivní shoda nebo seznam potřebných souborů s délkami a otisky. Klient při otevření znovu
ověří staženou sadu včetně revokací. Při poškození použije přibalenou sadu. Hranice se obnoví
jako maximum nezávislé hranice, potvrzeného `accepted.next`, čitelných hranic všech
publikovaných generací, ověřeného aktivního vydání a vydání v APK. Tím se doplní i
nezávislá hranice při prvním načtení staršího formátu úložiště. Odmítnutá
aktualizace, včetně sady pro novější aplikaci, hranici neposouvá.

Diagnostika rozlišuje limit, neověřený podpis, revokaci, nesoulad klíče, chybu konfigurace,
schématu, požadavek na novější aplikaci, starší vydání, equivokaci, cestu, hash, úplnost,
validaci a chybu úložiště. Ukazuje zdroj, číslo, počet log a podepsaný čas aktivního vydání. Stáří nad
60 dní vyvolá varování a sada zůstává použitelná.

### Výchozí sada a offline vydání

Výchozí soubory jsou v APK v `assets/flyer/recipes/`. Jejich integritu chrání podpis APK
a ověřují se také hashe a obsah. První vydání má `sequence = 1`, `keyId = "apk"` a žádný
`manifest.sig`. Před prvním podpisem může APK změnit obsah sady při stejném `sequence = 1`.
První podepsané vydání má `sequence` ≥ 2. APK 1.0.2 obsahuje samostatnou sadu schématu 2 bez log.
Podepsaná síťová sada může doplnit loga teprve po ověření všech souborů a aktivaci vydání.

### Ověření prvního veřejného klíče

Aplikace podle D42 důvěřuje klíči Ed25519 `6a7c61c9d75ed506` z veřejného souboru
`cartkit-recepty/keys/6a7c61c9d75ed506.pem`. V `RecipeKeys.trusted` je 32 surových bajtů
veřejného klíče. Prvních osm bajtů jejich SHA-256 určuje ID.

V datovém repozitáři lze ID ověřit přes OpenSSL. Příkaz `pubkey` ve vývojovém repozitáři
vypíše také surový klíč pro porovnání s konfigurací APK.

```bash
openssl pkey -pubin -in keys/6a7c61c9d75ed506.pem -outform DER | tail -c 32 | sha256sum | cut -c1-16
./gradlew :shared:jvmRun --args="pubkey '$PUBLIC_PEM'"
./gradlew --no-daemon --dependency-verification strict :shared:jvmTest --tests 'cz.cartkit.shared.flyer.RecipeKeysTest'
```

Pro každé vydání připrav čistý plochý adresář s katalogem, recepty, šablonami a seznamy prodejen.
Existující podpis nebo symlink příkaz `manifest` odmítne. Do příkazů dosaď absolutní cesty, číslo
dalšího vydání, čas v UTC a ID vypsané příkazem `pubkey`. Nástroj řadí soubory podle jména
a zapisuje deterministický `manifest.json`. Podpis proveď offline nad tímto souborem.

```bash
./gradlew :shared:jvmRun --args="manifest '$VYDANI' $SEQUENCE $ISSUED_AT $KEY_ID --min-app $VERSION_CODE"
openssl pkeyutl -sign -rawin -inkey "$OFFLINE/recipes.pem" -in "$VYDANI/manifest.json" -out "$VYDANI/manifest.sig"
./gradlew :shared:jvmRun --args="verify '$VYDANI' '$PUBLIC_PEM'"
```

U podepisovaného vydání vyžaduje CLI `--min-app N` s minimálním versionCode. `verify … --app-version N`
ověří kompatibilitu s konkrétním buildem.

### Kontrola aktualizací (D21)

Bez nakonfigurovaného klíče zůstává hosting bez kontaktu. V Nastavení se zobrazí „Aktualizace
receptů nejsou nastavené“. Stejně se přenos vypne při neplatné konfiguraci klíčů.
Kontrola probíhá při otevření Letáků nebo detailu karty podporovaného řetězce (§1).
Kontrola se spouští i při zobrazení záložky Karty (výchozí záložka, typicky po spuštění aplikace),
jen se zapnutou volbou „Loga obchodů“ a alespoň jednou kartou známého řetězce. Platí to i při přidání první takové karty.
Po zapnutí log v Nastavení se podmínky vyhodnotí při dalším zobrazení Karet.
Všechny spouštěče používají společný plánovač, který pokus zapíše před požadavkem.
Další pokus dovolí nejdřív 24 h od kontaktu s primárním zdrojem, po chybě před kontaktem za 5 min.
Záložní zdroj smí zkusit po chybě primárního s kontaktem, nejvýše jednou za 7 dní.
V 06 je jediným zdrojem GitHub Releases repozitáře `Losminek/cartkit-recepty`.

První přesměrování z `releases/latest/download/manifest.json` určí tag `r<N>`.
Podpis a soubory se berou z `releases/download/r<N>/`. Neplatný nebo chybějící tag zastaví
kontrolu. Po ověření podpisu a manifestu musí jeho `sequence` odpovídat číslu tagu, ještě před
stažením souborů. HTTP 404 na `latest` znamená „Zatím není vydání“. Chyba kontroly neblokuje
obnovu letáků s poslední přijatou nebo přibalenou sadou.

## 5. Cache a data

SQLDelight ukládá metadata pod klíčem `(chainId, branchId, sourceId)`, stránky navíc podle čísla.
Po úspěšném uložení seznamu v popředí se stáhne nejvýše osm různých obálek. Služba pro každou obsadí společnou bránu a obě povolení médií. Jeden požadavek přijme nejvýše 512 KiB, přesměrování ukončí přenos. Selhání obálky zachová úspěšný seznam i diagnostiku pobočky.

Podklady leží ve `filesDir/flyers/<chainId>/<sha256>.img`. Otisk vychází z ověřené URL včetně
query, aby různé varianty nesdílely nesprávný obrázek. Zápis končí atomickým přejmenováním.
Složeninu identifikuje dvojice otisků URL skutečně použitého podkladu a vrstvy. Při změně
kterékoli části se stará složenina přestane používat. Soubory dříve pojmenované pouze podle
vrstvy se při nejbližším povoleném stažení nahradí.
Při listování i při otevření akcí ze zpětného odkazu se kontroluje aktuální výběr řetězců.
U vypnutého řetězce zůstanou uložené stránky dostupné offline.

Úklid odstraní osiřelé soubory a letáky od následujícího obchodního dne po `validTo`
(Europe/Prague) i letáky vyřazené ze seznamu. Právě otevřený leták zůstává chráněný.
Při překročení 300 MB se uvolňují nejdřív jiné řetězce, v rámci skupiny nejdéle nezobrazené
obrázky. Nastavení ukáže velikost a umožní obsah po potvrzení vymazat. Limity obnov se zachovají včetně vyčerpaných 40 kontaktů pro akce dané verze letáku v témže obchodním dni.
Cache zůstává místní, ZIP přenáší pouze volbu prodejny.

## 6. Návaznosti

Pro aktualizace receptů používá CartKit 1.0 pouze GitHub Releases.
