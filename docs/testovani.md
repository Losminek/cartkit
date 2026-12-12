# Ověření CartKitu

1. Spusťte testy a lint z [postupu sestavení](toolchain.md). JVM testy pokrývají také migrace databáze, zálohy a validaci aktualizací.
2. V emulátoru s Androidem 15 a 16 přidejte smyšlenou kartu, zobrazte její kód, vytvořte seznam a ověřte uložení po restartu. Vyzkoušejte přidání položky z letáku, widget, připomenutí, export a obnovu ZIP.
3. Na telefonu ověřte, že se po přidání první karty řetězce z katalogu zobrazí jeho logo, pokud je součástí dostupné aktualizace sady. Zkoušku proveďte se zapnutou volbou „Loga obchodů“ bez otevření Letáků. Ověřte také načtení čárového kódu kamerou a jeho čitelnost na pokladně, chování widgetů po restartu a oznámení po udělení nebo odebrání oprávnění.
4. Při opravné verzi vyzkoušejte aktualizaci přes původní instalaci se stejným podpisem. Zkontrolujte zachování karet a seznamů i nalezení nového vydání v Obtainiu.
5. Při přechodu z 1.0.2 na 1.2.0 porovnejte prodejnu seznamu, položky, fotky a kódy karet před aktualizací a po ní. Otevřete několikrát stejnou kartu a vyzkoušejte její otevření z řady častých obchodů. Se zvětšením písma na 200 % zkontrolujte detail na výšku i na šířku, bílé pole kódu také v čistě černém režimu.
6. Obnovte seznam letáků s dostupnými obálkami na mobilních datech a pro další vybraný řetězec na Wi-Fi. Uložené obálky se zobrazí i offline. V otevřeném vícestránkovém letáku ověřte, že TalkBack při zaměření počítadla přečte aktuální stránku i celkový počet.
7. V samostatném testovacím profilu u oblíbené karty s číslem karty i zákazníka, poznámkou, fotkou a polohou obchodu zvolte Sdílet kartu. Přečtěte si v dialogu rozsah sdílení a zrušte ho. Nabídka sdílení se nesmí otevřít. Sdílení zopakujte a potvrďte. Do Souborů nebo e-mailu musí dorazit jediný ZIP. Po přepnutí do cílové aplikace a návratu ověřte, že ho stále otevřete. Smažte zkušební kartu a obnovte ji ze ZIPu volbou „Nahradit všechna data“ v tomto profilu. Porovnejte obě čísla, poznámku a fotku a ověřte, že se nepřenáší označení oblíbené karty ani poloha obchodu.
8. V letácích Penny, Billa a Rossmann vyberte výřez cenovky, také s datem nebo procentní slevou v okolí. Od potvrzení výřezu se do 10 s zobrazí správná cena nebo zůstane pole prázdné. Datum ani procento se jako cena nesmí předvyplnit.
9. Vytvořte seznam ze šablony s přibližně 40 položkami a fotkami. Změřte čas otevření, porovnejte přidané položky a duplicity. Při písmu 200 % a v tmavém režimu ověřte tlačítko Vytvořit i čitelnost zbývající nebo překročené částky. Zadejte cenu i rozpočet s desetinnou čárkou a poslechněte si souhrn přes TalkBack.
10. Ve dvou nákupech stejného obchodu odškrtněte pokaždé alespoň tři položky v průběhu alespoň dvou minut. Po uzavření nákupů (např. s odstupem přes 45 minut od posledního odškrtnutí) porovnejte pořadí v detailu a ve widgetu. Zkuste i přepnutí na pořadí přidání.
11. V čistém testovacím profilu obnovte ZIP se šablonou a rozpočtem do 1.2.0. Porovnejte obsah a ověřte, že se naučené pořadí nepřeneslo. V oddělené instalaci 1.0.2 ověřte přijetí zálohy bez šablon a rozpočtů a odmítnutí zálohy s každou z těchto voleb samostatně.

| Test | Zkouška čitelnosti u pokladny |
|---|---|
| F1c | Naskenujte Code 39 s páry `/D` → `$`, `/E` → `%`, `/K` → `+`, `/M` → `-`, `/N` → `.`, `/O` → `/`. Porovnejte uložený text a zkontrolujte přijetí originálu i zobrazeného kódu. |
