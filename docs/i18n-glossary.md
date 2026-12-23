# Interface glossary (English and Dutch)

> **Status:** Current (ADR 0057): every module of the application is translated. Extend it when a text brings a new concept.

Every Dutch interface text is written against this page, by a person or by a language model, so the same
concept has the same word on every screen. A pull request that adds text adds its Dutch, and picks the
words below.

## The rule

**Only six terms stay English in Dutch text, with their plurals:** template, stencil, catalog, release,
variant and tenant. They match the training, the guides on epistola.app and what customers already say
("Template publiceren", not "Sjabloon publiceren").

**Every other concept is translated.** There is no list of further English words to keep: "Omgevingen",
"Applicaties" and "Beheer" are Dutch on purpose.

**Every key has an entry in the Dutch file**, also when the Dutch text is the English word. A key whose
whole text is one of the six terms still gets its own Dutch entry: `ep.app.catalog-nav.templates=Templates`.

## Style

- **Informal "je" and "jouw"**, never "u": "Je hebt geen toegang tot deze tenant."
- Sentence case, like the English: only the first word and proper names start with a capital.
- A literal apostrophe is written `''` in a message (`Thema''s`), as in every bundle (ADR 0057 section 4).
- Product names and acronyms stay as they are: Epistola, API, PDF, LanguageTool.
- Compounds are written as one word, as Dutch does: "Kwaliteitsinstellingen", "Codelijsten".
  A compound with one of the six terms takes a hyphen: "Catalog-spiegel".

## The six terms

| English  | Dutch (the English word) | Plural    | Example                    |
| -------- | ------------------------ | --------- | -------------------------- |
| template | Template                 | templates | Template bekijken          |
| stencil  | Stencil                  | stencils  | Stencils                   |
| catalog  | Catalog                  | catalogs  | Alle catalogs              |
| release  | Release                  | releases  | Gepubliceerde releases     |
| variant  | Variant                  | variants  | Kies eerst een template... |
| tenant   | Tenant                   | tenants   | Van tenant wisselen        |

## Words used so far

| English                          | Dutch                        | Where                                      |
| -------------------------------- | ---------------------------- | ------------------------------------------ |
| application                      | applicatie                   | nav, text-stays-in-this-application        |
| attribute                        | kenmerk                      | catalog nav                                |
| audit                            | audit                        | nav (a Dutch word already)                 |
| cancel                           | annuleren                    | `ep.common.cancel`                         |
| changelog                        | wijzigingslog                | footer                                     |
| close                            | sluiten                      | `ep.common.close`                          |
| cluster                          | cluster                      | platform menu (a Dutch word already)       |
| code list                        | codelijst                    | catalog nav                                |
| comment                          | opmerking                    | finding discussion                         |
| consumers (job consumers)        | verwerkers                   | nav                                        |
| data contract                    | datacontract                 | to be used when its pages are translated   |
| data path                        | datapad                      | finding detail                             |
| data type                        | datatype                     | catalog nav                                |
| defaults                         | standaardwaarden             | nav                                        |
| dependency                       | afhankelijkheid              | catalog nav                                |
| deployment                       | uitrol                       | catalog nav                                |
| discussion                       | discussie                    | finding detail                             |
| disposition (of a finding)       | afhandeling                  | finding detail                             |
| document                         | document                     | nav                                        |
| draft                            | concept                      | to be used when draft pages are translated |
| element (in a template)          | element                      | finding detail                             |
| environment                      | omgeving                     | nav                                        |
| evidence                         | onderbouwing                 | finding detail                             |
| exchange (catalog exchange)      | uitwisseling                 | nav                                        |
| feature                          | functie                      | nav                                        |
| finding                          | bevinding                    | quality                                    |
| first seen / last seen           | eerst gezien / laatst gezien | quality                                    |
| font                             | lettertype                   | catalog nav                                |
| generation (of documents)        | generatie                    | nav                                        |
| help                             | help                         | user menu                                  |
| ignore (a finding)               | negeren                      | quality                                    |
| image                            | afbeelding                   | catalog nav                                |
| language                         | taal                         | language switch                            |
| load test                        | belastingtest                | nav                                        |
| log out                          | uitloggen                    | user menu                                  |
| logs                             | logboek                      | nav                                        |
| message                          | bericht                      | quality                                    |
| namespace                        | naamruimte                   | nav                                        |
| operations (nav group)           | beheer                       | nav                                        |
| outdated                         | verouderd                    | quality                                    |
| overview                         | overzicht                    | nav                                        |
| platform                         | platform                     | platform menu                              |
| profile                          | profiel                      | user menu                                  |
| quality                          | kwaliteit                    | nav, quality                               |
| raise a finding                  | bevinding melden             | quality                                    |
| raised by hand                   | handmatig gemeld             | quality                                    |
| read-only                        | alleen-lezen                 | catalog menu                               |
| reason                           | reden                        | quality                                    |
| resolve / resolved               | oplossen / opgelost          | quality                                    |
| rule (of a check)                | regel                        | quality                                    |
| settings                         | instellingen                 | nav                                        |
| severity                         | ernst                        | quality                                    |
| severities: info, warning, error | info, waarschuwing, fout     | quality                                    |
| source (of findings)             | bron                         | quality                                    |
| status                           | status                       | quality                                    |
| status: open, ignored, resolved  | open, genegeerd, opgelost    | quality                                    |
| stability: stable, beta, alpha   | stabiel, beta, alpha         | stage badges                               |
| subject (of a finding)           | onderwerp                    | finding detail                             |
| support                          | ondersteuning                | nav, support pages                         |
| theme                            | thema                        | catalog nav                                |
| unexpected error                 | onverwachte fout             | errors                                     |
| audience (of a changelog)        | doelgroep                    | changelog dialog                           |
| confirm                          | bevestigen                   | `ep.common.confirm`                        |
| deploy (verb)                    | uitrollen                    | home notices                               |
| dismiss                          | verbergen / sluiten          | banners, notices                           |
| done                             | klaar                        | `ep.common.done`                           |
| getting started                  | aan de slag                  | tenant home                                |
| move (a resource)                | verplaatsen                  | rename and move                            |
| parallel work                    | parallel werk                | version bar                                |
| rename                           | hernoemen                    | rename and move                            |
| scope (of a change)              | onderdeel                    | changelog dialog                           |
| session                          | sessie                       | session dialogs                            |
| unsaved work                     | niet-opgeslagen werk         | session dialogs                            |
| upcoming (version)               | aankomend                    | changelog dialog                           |
| version                          | versie                       | changelog dialog                           |
| withdrawn (a release)            | ingetrokken                  | home notices                               |

## Word forms

| English                        | Dutch                                    |
| ------------------------------ | ---------------------------------------- |
| "Page 2 of 5 (42 findings)"    | "Pagina 2 van 5 (42 bevindingen)"        |
| "1 catalog has an update"      | "1 catalog heeft een update beschikbaar" |
| "You don't have access to ..." | "Je hebt geen toegang tot ..."           |

## Open

- Error messages that name a kind of resource through an English argument ("Theme", "Code list") do not
  yet translate the kind ("thema", "codelijst").
- Words for the remaining modules are added here as their pages are translated.
