# Bouwplan Loop-fork met sync en dagscore

26/11/2026 · Wouter

## Doel en scope

We forken Loop Habit Tracker (versie 2.3.2, Kotlin) en voegen twee dingen toe: elk vinkje gaat automatisch naar je Health Hub, en een dagoverzicht toont hoe goed je je plan volgde. Al de rest (meldingen, reeksen, grafieken, widgets) blijft van Loop.

**Eerste versie (v1):**

- Sync: elk vinkje of elke ingevulde waarde gaat naar een nieuw endpoint op health.apps.vernaillen.dev.
- MCP-tool `habit_checks`: Claude leest je vinkjes, net zoals nu je HeartMath-sessies.
- Dagoverzicht: dagscore van vandaag ("6 van 8") en een tijdlijn van de laatste 30 dagen.

**Bewust niet in v1:** doelen die per week opbouwen (die pas je voorlopig met de hand aan), een widget voor de dagscore, en schrijven vanuit de server naar de app.

## Hoe de onderdelen samenwerken

Een vinkje legt vijf stappen af, van je telefoon tot in het weekoverzicht:

1. **Loop-fork op je Pixel:** je vinkt af in de app, in een melding of in een widget. Alle drie lopen via dezelfde `CreateRepetitionCommand`.
2. **Outbox (WorkManager):** het vinkje gaat in een wachtrij die blijft bestaan als je offline bent, en wordt verstuurd zodra er netwerk is.
3. **Health Hub-endpoint** `POST /ingest/habits`: slaat het vinkje op, met één rij per gewoonte per dag (laatste waarde wint).
4. **MCP-tool** `habit_checks`: geeft per dag de status per gewoonte en de dagscore.
5. **Claude:** leest de vinkjes in het weekoverzicht, zet ze in het logboek en legt ze naast Garmin en je dagscores.

De app blijft volledig bruikbaar zonder server: sync is een extraatje dat stil faalt en later opnieuw probeert.

## Wijzigingen in Loop

De sync haakt in op een bestaand mechanisme: `CommandRunner` meldt elk uitgevoerd commando aan luisteraars, en Loop's eigen `WidgetUpdater` werkt al zo. We voegen dus een luisteraar toe, zonder Loop's kernlogica aan te raken.

### Wat we in de code vonden

| Onderdeel | Bestand | Waarom belangrijk |
| --- | --- | --- |
| Vinkje opslaan | `uhabits-core/.../core/commands/CreateRepetitionCommand.kt` | Bevat `habit`, `date`, `value`, `notes`; app, melding en widget gebruiken allemaal dit commando |
| Luisteraars | `uhabits-core/.../core/commands/CommandRunner.kt` | `addListener()` en `onCommandFinished(command)` |
| Voorbeeld | `uhabits-android/.../widgets/WidgetUpdater.kt` | Luistert al naar `CreateRepetitionCommand` |
| Opstarten | `uhabits-android/.../HabitsApplication.kt` | Hier starten `widgetUpdater` en `reminderScheduler` met luisteren |
| Waarden | `uhabits-core/.../core/models/Entry.kt` | `YES_MANUAL`=2, `YES_AUTO`=1, `NO`=0, `SKIP`=3, `UNKNOWN`=-1; meetbare waarden × 1000 als geheel getal |
| Gewoonte | `uhabits-core/.../core/models/Habit.kt` | Heeft een stabiele `uuid`, plus `name`, `unit`, `targetType`, `targetValue`, `frequency` |
| HTTP | `uhabits-android/build.gradle.kts` | Ktor-client staat al in de app (`ktor` 1.6.8) |

### 1. Sync-luisteraar (nieuw pakket `org.isoron.uhabits.sync`)

- `HabitSyncListener : CommandRunner.Listener` vangt elk `CreateRepetitionCommand` op en zet een `SyncWorker` in de wachtrij.
- `SyncWorker` (WorkManager, nieuwe afhankelijkheid `androidx.work`) doet de `POST`, met de netwerkvoorwaarde "verbonden" en automatisch opnieuw proberen.
- Elke gebeurtenis krijgt een eigen `event_id` (UUID), zodat de server dubbels herkent.
- Server-URL en token komen uit `local.properties` via `BuildConfig`, zodat ze niet in git terechtkomen.
- Registratie: twee regels in `HabitsApplication.onCreate()` (`habitSyncListener.startListening()`), plus een provider in de dependency-injectie (`inject/`).

```kotlin
class HabitSyncListener(
    private val commandRunner: CommandRunner,
    private val workManager: WorkManager
) : CommandRunner.Listener {
    override fun onCommandFinished(command: Command) {
        if (command !is CreateRepetitionCommand) return
        val h = command.habit
        val data = workDataOf(
            "event_id" to UUID.randomUUID().toString(),
            "habit_uuid" to h.uuid,
            "habit_name" to h.name,
            "date" to command.date.toString(),   // JJJJ-MM-DD
            "value" to command.value,
            "numerical" to h.isNumerical,
            "unit" to h.unit,
            "target_type" to h.targetType.name,
            "target_value" to h.targetValue,
            "notes" to command.notes,
            "recorded_at" to Instant.now().toString()
        )
        workManager.enqueue(
            OneTimeWorkRequestBuilder<SyncWorker>()
                .setInputData(data)
                .setConstraints(Constraints(requiredNetworkType = NetworkType.CONNECTED))
                .build()
        )
    }
    fun startListening() = commandRunner.addListener(this)
}
```

- Extra in de instellingen: knop **"Alles opnieuw syncen (30 dagen)"** die per gewoonte `computedEntries.getByInterval(van, tot)` doorstuurt. Handig na de eerste installatie of als de server een tijd onbereikbaar was.

### 2. Dagoverzicht (nieuw scherm `DayOverviewActivity`)

- Bereikbaar via het menu op het hoofdscherm.
- **Dagscore** = gedaan ÷ verwacht. Per gewoonte, op basis van `habit.computedEntries.get(datum)`:
  - dagelijkse gewoonte: telt altijd mee; gedaan bij `YES_MANUAL`, of bij een meetbare waarde die het doel haalt (`AT_LEAST`: ≥ doel, `AT_MOST`: ≤ doel);
  - gewoonte met een ander schema (bv. zwemmen 1× per week): telt alleen mee op een dag dat je ze deed, zodat ze je score niet omlaag trekt;
  - `SKIP` telt niet mee.
- **Tijdlijn**: 30 staafjes (één per dag) met de dagscore, en eronder de lijst van vandaag.
- Rekenlogica in een aparte klasse `DayScoreCalculator` in `uhabits-core`, met unit tests.

## Server: endpoint en datamodel

Het endpoint komt in de bestaande Health Hub (health.apps.vernaillen.dev), naast de Health Connect-webhook die er al draait. De code staat in `~/git/health/health-connect-mcp` (Python 3.12, Starlette, SQLite) en draait daar als docker compose-container. Traefik op de Coolify-server stuurt alleen `/mcp` en `/ingest` door, daarom zit het endpoint onder `/ingest`.

**`POST /ingest/habits`** (volledige URL `https://health.apps.vernaillen.dev/ingest/habits`) — beveiligd met een eigen bearer-token `HABITS_TOKEN`, los van de `DEVICE_TOKEN` van Health Connect. Zolang `HABITS_TOKEN` leeg is, antwoordt het endpoint `503` en blijft de app opnieuw proberen.

```json
{
  "event_id": "5b0c…",
  "habit_uuid": "a1f3…",
  "habit_name": "Koude afsluiter",
  "date": "2026-11-27",
  "value": 60000,
  "numerical": true,
  "unit": "s",
  "target_type": "AT_LEAST",
  "target_value": 60,
  "notes": "",
  "recorded_at": "2026-11-27T07:52:10Z",
  "frequency_numerator": 1,
  "frequency_denominator": 1
}
```

- Antwoord `200` ook als `event_id` al bekend is, zodat herhaalde pogingen geen fout geven.
- Stuur `unit`, `target_type` en `target_value` mee: dan weet de server ook of een meetbare waarde het doel haalde.
- Stuur ook het schema mee (`frequency_numerator` keer per `frequency_denominator` dagen, 1/1 = dagelijks): zonder dat kan de server een wekelijkse gewoonte niet van een dagelijkse onderscheiden.

**Tabellen**

| Tabel | Kolommen | Sleutel |
| --- | --- | --- |
| `habit_entries` | `habit_uuid`, `local_date`, `value`, `notes`, `recorded_at`, `event_id` | uniek op (`habit_uuid`, `local_date`); nieuwste `recorded_at` wint, ongeacht de volgorde van aankomst |
| `habits` | `habit_uuid`, `name`, `numerical`, `unit`, `target_type`, `target_value`, `last_seen` | `habit_uuid`; bijgewerkt bij elk nieuwer vinkje |
| `habit_events` | elke gebeurtenis één keer, met `payload_id` naar de ruwe body in `raw_payloads` | `event_id`; herkent dubbels |

`value` wordt ruw opgeslagen. Omzetten (bij de MCP-tools): meetbaar → `value / 1000`; anders `2` = gedaan, `1` = automatisch gedaan, `0` = niet gedaan, `3` = overgeslagen, `-1` = gewist (telt als geen vinkje).

## MCP-tool voor Claude

Twee tools in de bestaande Health Hub-MCP, in dezelfde stijl als `mindfulness_sessions`:

| Tool | Invoer | Geeft terug |
| --- | --- | --- |
| `habit_checks` | `date_from`, `date_to` | per dag: elke gewoonte met status (gedaan / niet gedaan / overgeslagen / waarde + doel gehaald), plus de dagscore |
| `habit_list` | — | alle gewoonten met naam, eenheid, doeltype en doelwaarde |

- De dagscore wordt op de server met dezelfde regels berekend als in de app, zodat app en weekoverzicht hetzelfde getal tonen.
- Zet in de beschrijving van de tool een kanttekening als een dag nog niet gesynchroniseerd lijkt (geen enkel vinkje na 20u).

## Bouwen, installeren en bijhouden

De fork wordt een aparte app naast de F-Droid-versie, met je eigen handtekening.

- **Andere app-ID:** zet `applicationId` in `uhabits-android/build.gradle.kts` op bv. `dev.vernaillen.uhabits` en de naam op "Loop (W)". Zo botst ze niet met de F-Droid-versie, die met een andere sleutel ondertekend is.
- **Ondertekenen:** maak één eigen keystore en bewaar die veilig (bv. in je wachtwoordmanager). Kwijt = geen updates meer mogelijk zonder herinstallatie.
- **Gegevens overzetten:** exporteer in de F-Droid-Loop een volledige back-up (databasebestand) en importeer die in de fork. Gebruik daarna "Alles opnieuw syncen" om de server te vullen.
- **Installeren op GrapheneOS:** eerst via `adb install`; later via een release in je (privé) GitHub-repo en Obtainium voor automatische updates.
- **Updates van Loop binnenhalen:** werk op een branch `wouter` bovenop de laatste release-tag. Bij een nieuwe Loop-versie: `git fetch upstream --tags` en `git rebase <nieuwe tag>`. Omdat bijna alle code in eigen bestanden zit, blijven conflicten klein.
- **Licentie:** GPLv3. Voor eigen gebruik geen verplichtingen; deel je ooit de APK, deel dan ook de broncode.

## Stappenplan

Vier blokken; na blok 2 werkt de sync al van begin tot eind.

**Blok 1 — Opzet (½ avond)**

- [x] Fork `iSoron/uhabits` naar een privé GitHub-repo, branch `wouter` vanaf de laatste release-tag (werkt op `feature/sync-dagscore` vanaf `v2.3.2`)
- [ ] App-ID, naam en eigen keystore instellen; bouwen en installeren met `adb`
  - [x] App-ID `dev.vernaillen.uhabits`, naam "Loop (W)", FileProvider-authority volgt de app-ID; ondertekening via `loop.keyStore`, `loop.keyAlias`, `loop.keyPassword`, `loop.storePassword` in `local.properties`
  - [ ] Keystore aanmaken en installeren met `adb` (Wouter)
- [ ] Back-up uit de F-Droid-Loop importeren in de fork

**Blok 2 — Sync (1 avond)**

- [x] Health Hub: tabellen + `POST /ingest/habits` met token (in `health-connect-mcp`, gemerged via PR #1 en uitgerold op 28/11/2026)
- [x] Loop: `androidx.work` toevoegen, `HabitSyncListener` + `SyncWorker`, registratie in `HabitsApplication`
  - URL en token in `local.properties`: `habitSync.url` (volledige endpoint-URL) en `habitSync.token`; leeg = sync uit
  - Loop vroeg geen internettoegang aan; de fork voegt `INTERNET` en `ACCESS_NETWORK_STATE` toe aan het manifest
  - `SyncWorker` gebruikt `HttpURLConnection` i.p.v. Ktor (Ktor 1.6.8 werd nergens gebruikt); 5xx/408/429/netwerkfout = opnieuw proberen (max. 15 keer), andere 4xx = laten vallen
  - `value` gaat ruw mee, ook `-1` (UNKNOWN) als een vinkje gewist werd: de server moet die dag dan leegmaken
- [x] Instellingen: knop "Alles opnieuw syncen (30 dagen)"
  - Onder "Database"; stuurt de echt ingevoerde vinkjes (`originalEntries`), niet de door Loop berekende, zodat de server dezelfde gebeurtenissen krijgt als bij gewoon afvinken
- [ ] Test: vinkje in app, melding én widget komen aan; vliegtuigmodus → later alsnog verstuurd
  - [x] Opnieuw syncen vanuit de instellingen: 2 vinkjes aangekomen (28/11/2026)
  - [ ] Vinkje in de app, in een melding en in een widget
  - [ ] Vliegtuigmodus: vinkje wordt later alsnog verstuurd

**Blok 3 — Claude koppelen (½ avond)**

- [x] MCP-tools `habit_checks` en `habit_list` in de Health Hub
  - [x] Gebouwd en getest (branch `feature/habit-tools` in `health-connect-mcp`); dagscore in `health_hub/aggregate/habit_score.py`
  - [x] Gemerged via PR #2 en uitgerold op 28/11/2026
- [ ] Claude past het weekoverzicht aan om de vinkjes te gebruiken

**Blok 4 — Dagoverzicht (1–2 avonden)**

- [ ] `DayScoreCalculator` in `uhabits-core` + unit tests
- [ ] `DayOverviewActivity` met dagscore en tijdlijn van 30 dagen, bereikbaar via het menu

## Startprompt voor Claude Code

Plak dit in Claude Code, in de map van je fork, en begin met blok 1 en 2:

```text
Dit is een fork van Loop Habit Tracker (iSoron/uhabits, Kotlin, GPLv3) voor eigen gebruik.
Lees eerst het bouwplan in docs/BOUWPLAN.md.

Doel nu: blok 1 en 2.
1. Zet applicationId op dev.vernaillen.uhabits en de app-naam op "Loop (W)".
   Signing via een keystore uit local.properties (niet in git).
2. Voeg een pakket org.isoron.uhabits.sync toe:
   - HabitSyncListener implementeert CommandRunner.Listener en reageert alleen op
     CreateRepetitionCommand (zie WidgetUpdater als voorbeeld).
   - SyncWorker (androidx.work) post JSON naar BuildConfig.HABIT_SYNC_URL met
     bearer-token BuildConfig.HABIT_SYNC_TOKEN; netwerkvoorwaarde CONNECTED,
     exponential backoff. Gebruik de bestaande Ktor-client.
   - Registreer de listener in HabitsApplication.onCreate() via de bestaande DI.
   - Instelling "Alles opnieuw syncen (30 dagen)".
3. Houd wijzigingen aan bestaande Loop-bestanden zo klein mogelijk.
4. Voeg unit tests toe voor de JSON-mapping (waarden: YES_MANUAL=2, NO=0, SKIP=3,
   meetbare waarden x1000).
5. Werk na elke afgeronde stap de vinkjes in het stappenplan van docs/BOUWPLAN.md bij
   en commit + push, zodat de voortgang ook buiten deze sessie zichtbaar is.
Toon eerst je plan en de bestanden die je wil aanraken, en wacht op mijn akkoord.
```

## Open vragen

- [x] In welke taal en met welke database draait de Health Hub? Python 3.12 met Starlette en SQLite (`~/git/health/health-connect-mcp`).
- [x] Mag de Health Hub een tweede token krijgen, of hergebruik je het bestaande schema voor de Health Connect-webhook? Eigen token `HABITS_TOKEN`: zit het in de APK en lekt het, dan kan iemand alleen nep-vinkjes sturen, geen gezondheidsdata.
- [ ] Pixel met GrapheneOS al in gebruik, of eerst installeren op je huidige telefoon?
- [ ] Welke gewoonten zet je erin? Ik kan een lijst opstellen op basis van het regulatieplan (uur, schema, doelwaarde).

Bron: Loop-code bekeken op de `dev`-branch van [iSoron/uhabits](https://github.com/iSoron/uhabits) (versie 2.3.2), 26/11/2026.
