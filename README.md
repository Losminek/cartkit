# CartKit

Věrnostní karty, letáky a nákupní seznamy pro Android 10 a novější. Peněženka zobrazuje karty v mřížce a často používané obchody v horní řadě. Po otevření karty najdete kód na bílé účtence. Kartu můžete sdílet jako ZIP. Seznam sestavíte ze šablony nebo do něj přidáte položku přímo z letáku. Když zadáte ceny, uvidíte odhad za celý seznam i za položky v košíku. Odhad můžete porovnat s rozpočtem. Karty a seznamy fungují offline, bez účtu.

Pokud jste si obchod založili sami, peněženka vám při shodě názvu nabídne jeho propojení s katalogem. Obchod můžete vybrat i při úpravě karty. Získáte dostupné logo a letáky řetězce a své karty i seznamy najdete na původním místě. [Karty obchodů](docs/funkce/karty.md)

Z aktivního seznamu obchodu můžete otevřít jeho kartu a u pokladny klepnutím zvětšit kód přes celou obrazovku. Ve stažených letácích můžete hledat podle názvu položky nebo textu stránky. Pokud nabídka vybrané prodejny odpovídá hlídanému výrazu, uvidíte u karty i seznamu obchodu odkaz „Hlídané akce“.

## Instalace a aktualizace

Z [GitHub Releases](https://github.com/Losminek/cartkit/releases/latest) stáhněte soubor `cartkit-X.Y.Z.apk`. Ověřte ho postupem níže, otevřete v Androidu a potvrďte instalaci. Pokud systém vyžádá oprávnění k instalaci z tohoto zdroje, po dokončení ho můžete zase vypnout. Novější verzi instalujte přes stávající aplikaci, aby zůstaly karty i seznamy.

V Obtainiu přidejte jako zdroj GitHub adresu `https://github.com/Losminek/cartkit`. Stabilní vydání má jedno univerzální APK. Kontrolu nové verze nabízí také Nastavení v CartKitu.

## Ověření staženého vydání

Do prázdné složky uložte APK, `SHA256SUMS` a `latest.json` ze stejného vydání. Nastavte `ASSETS` na cestu k této složce. Ověření vyžaduje **Android SDK Build Tools 36.0.0**. Nastavte `ANDROID_HOME` na kořen Android SDK, ve kterém máte tuto verzi nainstalovanou. Pro vydání 1.3.0 spusťte z kořene zdrojového stromu tagu `v1.3.0` následující příkaz.

```bash
tools/verify_release_assets.sh "$ASSETS" v1.3.0
```

Skript vyžaduje v `SHA256SUMS` právě jeden součet pro `cartkit-1.3.0.apk` a jeden pro `latest.json`. Ověří oba součty i podpis APK proti otisku certifikátu vydavatele. Instalujte až po úspěšné kontrole. [Distribuční dokumentace](docs/distribuce.md) · [Otisk na stránce aplikace](https://www.daniel.losak.cz/cartkit)

## Soukromí a omezení

Při otevření Letáků nebo detailu karty podporovaného řetězce CartKit podle plánu kontroluje aktualizace podepsané sady dat na GitHubu. Sadu CartKit kontroluje také při zobrazení záložky Karty (výchozí záložka, typicky po spuštění aplikace), pokud máte zapnutou volbu „Loga obchodů“ a alespoň jednu kartu známého řetězce. Stejná pravidla platí při přidání první takové karty. Plánovač dovolí další pokus nejdřív 24 h od posledního kontaktu, po chybě před kontaktem za 5 min. S její aktualizací se stáhnou i dostupná loga obchodů. Do té doby uvidíte barvu a iniciálu. Dostupnost letáku závisí na zdroji obchodu. Některé řetězce se otevírají v prohlížeči.

Při úspěšné obnově seznamu letáků v popředí si CartKit ze zdroje letáků stáhne i dostupné obálky. Automatická obnova po úspěchu má odstup alespoň 24 hodin, ruční obnova alespoň 15 minut od posledního kontaktu s řetězcem. Stažené obálky najdete i offline. Počty otevření karet pro řadu častých obchodů zůstávají pouze v telefonu, mimo ZIP zálohu.

Seznam i widget mohou po dvou nákupech řadit položky podle pořadí, v jakém je v obchodě odškrtáváte. Toto pořadí se učí jen v telefonu. Vlastní ZIP záloha přenáší šablony a rozpočty. [Nákupní seznamy](docs/funkce/seznamy.md) · [Kompatibilita záloh](docs/funkce/zalohy-migrace.md)

Z jiné aplikace můžete do CartKitu sdílet text nebo jeden obrázek. V seznamu můžete také přes „Přidat ze snímku obrazovky“ vybrat snímek z telefonu. Obrázek oříznete přímo v CartKitu a volitelně necháte rozpoznat text v telefonu. Před uložením zkontrolujte název, cenu a cílový seznam. Před odinstalací exportujte vlastní ZIP zálohu. [Soukromí](https://www.daniel.losak.cz/cartkit/privacy) · [Podmínky užití](https://www.daniel.losak.cz/cartkit/podminky)

CartKit je nezávislý na obchodních řetězcích. Názvy a ochranné známky patří jejich vlastníkům.

Postup sestavení je v [toolchainu](docs/toolchain.md), licence kódu v [LICENSE](LICENSE) a přehled cizích součástí v [NOTICE](NOTICE).
