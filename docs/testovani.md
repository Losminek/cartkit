# Ověření CartKitu

1. Spusťte testy a lint z [postupu sestavení](toolchain.md). JVM testy pokrývají také migrace databáze, zálohy a validaci aktualizací.
2. V emulátoru s Androidem 15 a 16 přidejte smyšlenou kartu, zobrazte její kód, vytvořte seznam a ověřte uložení po restartu. Vyzkoušejte přidání položky z letáku, widget, připomenutí, export a obnovu ZIP.
3. Na telefonu ověřte, že se po přidání první karty řetězce z katalogu zobrazí jeho logo, pokud je součástí dostupné aktualizace sady. Zkoušku proveďte se zapnutou volbou „Loga obchodů“ bez otevření Letáků. Ověřte také načtení čárového kódu kamerou a jeho čitelnost na pokladně, chování widgetů po restartu a oznámení po udělení nebo odebrání oprávnění.
4. Při opravné verzi vyzkoušejte aktualizaci přes původní instalaci se stejným podpisem. Zkontrolujte zachování karet a seznamů i nalezení nového vydání v Obtainiu.

| Test | Zkouška čitelnosti u pokladny |
|---|---|
| F1c | Naskenujte Code 39 s páry `/D` → `$`, `/E` → `%`, `/K` → `+`, `/M` → `-`, `/N` → `.`, `/O` → `/`. Porovnejte uložený text a zkontrolujte přijetí originálu i zobrazeného kódu. |
