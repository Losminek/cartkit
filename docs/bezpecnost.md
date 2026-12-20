# Bezpečnost a soukromí

## 1. Oprávnění a systémové vstupy

CartKit pracuje bez účtu. Fotoaparát používá pro skenování kódu a pořízení fotografie, galerii otevírá systémovým výběrem. O povolení oznámení žádá u připomenutí a volitelné kontroly akcí na pozadí. Polohu zjišťuje na žádost uživatele ve viditelné aplikaci. Uložené souřadnice obchodu jsou součástí vlastní zálohy. [Připomenutí a poloha](funkce/pripominky-u-obchodu.md)

Odkazy z widgetů a zkratek otevírají aktivitu. Explicitní požadavek s platným ID karty může změnit čas jejího posledního použití a zobrazit její kód. Widgety karet zpřístupní launcheru barvu a název obchodu. Při odškrtnutí položky z widgetu aplikace ověří vlastníka widgetu, aktuálně přiřazený seznam a příslušnost položky.

## 2. Data a záloha

Databáze, fotky a cache jsou v soukromém prostoru aplikace. Automatická systémová záloha je vypnutá. Uživatelský ZIP je čitelný bez hesla. Při obnově aplikace kontroluje cesty, velikosti, otisky a vlastníky médií. Před zápisem zobrazí náhled. [Formát zálohy](funkce/zalohy-migrace.md)

CartKit uchovává jednu rozepsanou kartu v soukromém adresáři `noBackupFilesDir/card-draft` v telefonu. Pole formuláře i nově přidané fotky tam zůstanou i po ukončení aplikace. Po uložení nebo zahození karty aplikace koncept i jeho pracovní fotky odstraní. Při načtení konceptu po dalším spuštění uklidí i opuštěné fotky. Vlastní ZIP záloha rozepsanou kartu ani její fotky nepřenáší.

Volitelné číslo zákazníka patří ke kartě a přenáší se vlastní ZIP zálohou. Tlačítkem Kopírovat jej předáte do systémové schránky.

Šablony nákupů a nastavené rozpočty se ukládají do vlastní ZIP zálohy. Z časů a pořadí odškrtnutí položek v detailu nebo ve widgetu si CartKit v telefonu odvozuje pořadí pro obchod a případně prodejnu. Rozpracovaná odškrtnutí, naučené pořadí a počet nákupů jsou jen místní. Widget uchovává snímek pořadí v soukromém úložišti aplikace. Tyto údaje o řazení se do zálohy ani do sdíleného seznamu nepřenášejí. Šablony, výpočet ceny, rozpočet i řazení fungují bez přístupu k síti.

Při nabídce propojení s katalogem CartKit porovná název vlastního obchodu s katalogem v telefonu. Volba „Teď ne“ uloží do místních předvoleb identifikátory nabídnutých obchodů, aby je peněženka při příštím otevření znovu nenabídla. Tyto předvolby jsou mimo uživatelskou ZIP zálohu.

Otevření karty také zvýší místní počítadlo. Podle součtu otevření karet jednoho obchodu CartKit řadí často používané obchody. Počty zůstávají jen v telefonu, mimo synchronizaci, zálohu i sdílenou kartu.

Přes nabídku Sdílet může CartKit přijmout text nebo jeden obrázek. Akce „Přidat ze snímku obrazovky“ otevře systémový výběr fotek. Výběr oblasti a rozpoznání textu probíhají v telefonu. Po potvrzení se výřez uloží jako fotka položky. Zahrne se do vlastní zálohy a při dalším sdílení seznamu jej můžete přiložit jako fotku z galerie. [Sdílení obrázků a textu](funkce/seznamy.md)

Při sdílení seznamu s fotkami připraví CartKit pro každé předání vlastní složku v soukromé mezipaměti `cache/share/`. Cílová aplikace dostane dočasný přístup ke čtení přiložených kopií. Při spuštění CartKitu a při dalším sdílení seznamu s fotkami se smažou kopie starší než 24 hodin. Pokud počet předání překročí 16, smažou se nejstarší. Samotné sdílení textu úklid nespouští.

Před zobrazením dialogu pro sdílení karty připraví CartKit nešifrovaný ZIP v soukromé
mezipaměti mimo dosah FileProvideru. Dialog zobrazí rozsah sdílení a upozorní na vynechané
nečitelné fotky. Při zrušení dialogu nebo opuštění detailu CartKit pracovní kopii smaže.
Pokud proces s otevřeným dialogem zanikne, CartKit zbytek uklidí při prvním otevření
úložiště v novém procesu.

Teprve po potvrzení přesune CartKit ZIP do `cache/card-share/` a otevře systémovou
nabídku sdílení. Vybraná aplikace získá dočasný přístup ke čtení jediného URI.

Archiv obsahuje vybranou kartu, čitelné fotky a údaje obchodu bez souřadnic. Čas posledního
použití, příznaky oblíbených a pořadí se při sdílení vynulují. Po uplynutí 24 hodin od
potvrzení se sdílený ZIP smaže při dalším otevření úložiště v novém procesu nebo při
potvrzení dalšího sdílení.

Pro odznak „Nový“ si CartKit v telefonu pamatuje viděné letáky podle řetězce, prodejny, ID letáku u zdroje a začátku platnosti. Po otevření letáku odznak zmizí. Po konci platnosti se záznam smaže při dalším vyhodnocení odznaků. Nastavení čte z místních předvoleb čas pořízení poslední plné zálohy na tomto telefonu. Tento čas se přepíše po dokončení dalšího plného exportu. Evidence viděných letáků i čas zálohy jsou mimo uživatelský ZIP.

## 3. Síť a recepty

Aplikace používá HTTPS pro letáky, podepsané sady receptů a log a aktualizace aplikace. Vzdálená služba vidí IP adresu, čas a požadovanou cestu. Vybraný obchod může určit adresu požadavku. Hledaný výraz pro hlídání se vyhodnocuje v telefonu.

Recept určuje povolené operace nad daty. Interpret a seznamy povolených hostů dodává aplikace. Před použitím síťové sady ověří podpis Ed25519, sekvenci, velikosti a SHA-256 jednotlivých souborů. Přibalenou počáteční sadu chrání podpis APK. [Pravidla pro recepty, limity a obnovu](funkce/letaky.md)

## 4. Loga a obsah obchodů

Loga se stahují jako součást podepsané sady z GitHub Releases společně s recepty. CartKit sadu kontroluje při otevření Letáků nebo detailu karty podporovaného řetězce. Sadu CartKit kontroluje také při zobrazení záložky Karty (výchozí záložka, typicky po spuštění aplikace), pokud máte zapnutou volbu „Loga obchodů“ a alespoň jednu kartu známého řetězce. Stejná pravidla platí při přidání první takové karty. Plánovač dovolí další pokus nejdřív 24 h od posledního kontaktu, po chybě před kontaktem za 5 min. Weby obchodů se kvůli logům nekontaktují. Volba „Loga obchodů“ řídí jejich zobrazení. Po zapnutí log v Nastavení se podmínky vyhodnotí při dalším zobrazení Karet. Po vypnutí log už běžící kontrola doběhne. Přibalená sada v APK loga neobsahuje, místo nich se zobrazí barva a iniciála. Stažená loga zůstávají v aktivní sadě mimo vlastní ZIP zálohu.

Po úspěšné obnově seznamu letáků v popředí stáhne CartKit z povolených hostů letáků až osm různých obálek na řetězec, postupně a při stejné obnově. Po úspěchu připadá další automatická obnova na dobu nejdříve za 24 hodin pro stejný řetězec a prodejnu. Ruční obnova vyžaduje odstup alespoň 15 minut od kontaktu s řetězcem. Hlídání na pozadí obálky vynechává. Obálky a stránky jsou v místní cache mimo zálohu. Výřez uložený z prohlížeče letáků jako fotka položky se do vlastní ZIP zálohy zahrne a při systémovém sdílení seznamu se vynechá.

## 5. Aktualizace aplikace

CartKit kontroluje verzi na webu autora a při chybě může použít GitHub Releases. Před nabídkou ověřuje formát odpovědi, povolené odkazy a shodu otisku s certifikátem instalace. Stažení otevře v prohlížeči. [Pravidla aktualizací](funkce/aktualizace.md) · [Soukromé hlášení chyby](../SECURITY.md)
