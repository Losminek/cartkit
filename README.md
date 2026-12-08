# CartKit

Věrnostní karty, letáky a nákupní seznamy pro Android 10 a novější. Karty a seznamy můžete používat offline, bez účtu. Z letáku lze uložit položku do seznamu.

## Instalace a aktualizace

Z [GitHub Releases](https://github.com/Losminek/cartkit/releases/latest) stáhněte soubor `cartkit-X.Y.Z.apk`. Ověřte ho postupem níže, otevřete v Androidu a potvrďte instalaci. Pokud systém vyžádá oprávnění k instalaci z tohoto zdroje, po dokončení ho můžete zase vypnout. Novější verzi instalujte přes stávající aplikaci, aby zůstaly karty i seznamy.

V Obtainiu přidejte jako zdroj GitHub adresu `https://github.com/Losminek/cartkit`. Stabilní vydání má jedno univerzální APK. Kontrolu nové verze nabízí také Nastavení v CartKitu.

## Ověření staženého vydání

Do prázdné složky uložte APK, `SHA256SUMS` a `latest.json` ze stejného vydání. Nastavte `ASSETS` na cestu k této složce. Ověření vyžaduje **Android SDK Build Tools 36.0.0**. Nastavte `ANDROID_HOME` na kořen Android SDK, ve kterém máte tuto verzi nainstalovanou. Pro vydání 1.0.1 spusťte z kořene zdrojového stromu tagu `v1.0.1` následující příkaz.

```bash
tools/verify_release_assets.sh "$ASSETS" v1.0.1
```

Skript vyžaduje v `SHA256SUMS` právě jeden součet pro `cartkit-1.0.1.apk` a jeden pro `latest.json`. Ověří oba součty i podpis APK proti otisku certifikátu vydavatele. Instalujte až po úspěšné kontrole. [Distribuční dokumentace](docs/distribuce.md) · [Otisk na stránce aplikace](https://www.daniel.losak.cz/cartkit)

## Soukromí a omezení

Letáky a loga se stahují při používání aplikace. Dostupnost letáku závisí na zdroji obchodu. Některé řetězce se otevírají v prohlížeči. Rozpoznaný text a cenu při přidání do seznamu zkontrolujte. Před odinstalací exportujte vlastní ZIP zálohu. [Soukromí](https://www.daniel.losak.cz/cartkit/privacy) · [Podmínky užití](https://www.daniel.losak.cz/cartkit/podminky)

CartKit je nezávislý na obchodních řetězcích. Názvy a ochranné známky patří jejich vlastníkům.

Postup sestavení je v [toolchainu](docs/toolchain.md), licence kódu v [LICENSE](LICENSE) a přehled cizích součástí v [NOTICE](NOTICE).
