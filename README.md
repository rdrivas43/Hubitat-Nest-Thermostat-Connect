# Nest Thermostat Connect for Hubitat

**Current version:** 1.2.2 (app 1.2.2, driver 1.1.0). See [Changelog](#changelog).

Control Nest thermostats from Hubitat, including the Nest Learning Thermostat (4th gen), through Google's Smart Device Management (SDM) API.

This is a cloud connection. If your internet or Google is down, the thermostat keeps running by itself but Hubitat can't see or change it.

## Install

**With Hubitat Package Manager:** choose **Install > From a URL**, enter the link below, then continue at step 3.

```
https://raw.githubusercontent.com/rdrivas43/Hubitat-Nest-Thermostat-Connect/main/packageManifest.json
```

**By hand:** in steps 1 and 2 you can click **Import** and use these links instead of pasting the code.

```
https://raw.githubusercontent.com/rdrivas43/Hubitat-Nest-Thermostat-Connect/main/NestThermostat-Driver.groovy
https://raw.githubusercontent.com/rdrivas43/Hubitat-Nest-Thermostat-Connect/main/NestThermostat-App.groovy
```

1. **Drivers Code > New Driver**: paste `NestThermostat-Driver.groovy` and save.
2. **Apps Code > New App**: paste `NestThermostat-App.groovy` and save.
3. Still in the app code, click **OAuth > Enable OAuth in App > Update**, then save.
4. **Apps > Add User App > Nest Thermostat Connect**, tap **Done**, then open the app again.

## Connect to Google

**If you already run Nest Camera Stream**, use the same Google project. Enter the same Device Access Project ID, OAuth Client ID and Client Secret.

**If not**, you need a Google Cloud OAuth client and a Device Access project (one-time US $5 fee). Follow Steps 1 and 2 of the [Nest Camera Stream guide](https://github.com/rdrivas43/Nest-tohubitat#readme). They are the same for thermostats.

Then:

1. Tap **Authorize with Google** and pick the Google account that owns the thermostats.
2. On the Nest permissions screen, switch on each thermostat. **Leave cameras that are already on switched on**, or Nest Camera Stream can lose them.
3. When you see "Connected", go back to the app and reopen it.
4. Tick the thermostats that belong to this hub and tap **Done**.

For a second hub, repeat the install there with the same three Google values and tick that home's thermostats.

## What each thermostat device has

| Feature | Commands | Attributes |
|---|---|---|
| Mode | `heat`, `cool`, `auto`, `off`, `setThermostatMode` | `thermostatMode` |
| Temperature | `setHeatingSetpoint`, `setCoolingSetpoint`, `setHeatCoolSetpoints` | `temperature`, `heatingSetpoint`, `coolingSetpoint`, `thermostatSetpoint` |
| Eco | `ecoOn`, `ecoOff` | `ecoMode`, `ecoHeatingSetpoint`, `ecoCoolingSetpoint` |
| Fan | `fanOn`, `fanAuto`, `runFan(minutes)` | `thermostatFanMode`, `fanTimerEnds` |
| Status | `refresh` | `thermostatOperatingState`, `humidity`, `healthStatus`, `status` |

## Text alerts

The app can text you through [Twilio](https://www.twilio.com) when something goes wrong.

In section 5, turn on **Send text alerts with Twilio** and enter:

| Setting | Value |
|---|---|
| Account SID | Starts with `AC`, from the Twilio Console |
| API Key SID | Starts with `SK`. Recommended; leave it blank to use the Auth Token instead |
| API Key Secret | The key's secret, or your Auth Token if you left the API Key SID blank |
| From | Your Twilio number (`+16175551234`) or a Messaging Service SID (`MG...`) |
| Send to | One or more numbers, separated by commas |

Then tap **Send a test text** and reopen the page after a minute to see whether it was delivered. The test ignores quiet hours and the maximum.

### When to text (section 6)

| Setting | What it does | Standard |
|---|---|---|
| Send a text when | Pick any of: thermostat offline, back online, Google sign-in stops working, Google can't be reached, Google working again, a change from Hubitat couldn't be sent | All |
| Wait before texting | A problem that clears up in this time isn't texted. Failed changes are always texted right away | 5 minutes |
| Remind me | Repeats the text while the problem lasts | Never |
| Stop after | How many reminders to send; 0 keeps going | 3 |
| Maximum alerts | Per hour or per day. Each alert goes to every number you listed | 10 per hour |
| Quiet hours | No texts between these times. What still matters is texted when they end | Off |

"Back online" and "working again" are only sent if you were texted about the problem.

### What the texts say (section 7)

Write your own wording for each kind of text, or leave it blank for the standard one. A preview shows under each box.

| Placeholder | Becomes |
|---|---|
| `%hub%` | The hub's name |
| `%thermostat%` | The thermostat's name |
| `%reason%` | What happened, e.g. "is offline" |
| `%temp%` `%humidity%` `%mode%` `%setpoint%` | Last known readings |
| `%duration%` | How long the problem has lasted |
| `%count%` | Text number for this problem (1, 2, 3...) |
| `%time%` `%date%` | When the text was sent |

Example: `%thermostat% at %hub% has been offline %duration%. It was %temp%, set to %setpoint%.`

### Limits

- Failed texts are retried after 1, 5 and 15 minutes.
- The hub needs internet and power to send anything, so an outage at the house can't be reported.
- These are not low-temperature alerts.

## Good to know

- **Updates:** changes made at the thermostat or in Google Home show up within about a minute. Changes made from Hubitat show right away.
- **Limits:** Google allows 5 commands a minute and 100 an hour per thermostat. The app combines quick temperature changes and retries when Google says to slow down.
- **Eco:** Google rejects temperature changes during Eco. The app ignores them unless you turn on "Turn Eco off when Hubitat changes a temperature". Choosing a mode always ends Eco. While Eco is on, the setpoints shown are the Eco temperatures.
- **Setpoints follow the mode:** in heat mode only the heating setpoint can change, in cool mode only the cooling one. In auto the two must be at least 3 °F (1.5 °C) apart.
- **Fan "on" is a timer.** It runs for the time set in the device preferences (15 minutes by default), then returns to auto.
- **Not offered by Google's API:** schedules, emergency heat, changing the Eco temperatures, and separate Nest Temperature Sensor readings.

## Logging

Each thermostat's device page has a **Logging** preference: warnings only, main changes (mode, Eco, setpoints, fan; the standard), or every change. Every change still shows under **Events**.

The app logs real problems only. To see everything it does, including short Google hiccups and retries, turn on **Debug logging** in section 4; it turns itself off after 30 minutes.

## Troubleshooting

| Problem | Fix |
|---|---|
| "OAuth is not enabled" | Do Install step 3, then reopen the app |
| "Can't link to ..." on Google's page | The OAuth Client ID in the Device Access console doesn't match the one in the app |
| Sign-in expires every 7 days | In Google Auth Platform > Audience, publish the app to "In production" |
| No thermostats found | Re-authorize and switch the thermostats on; check they are in the Google Home app under this account |
| Device not created | Install the driver, then open the app and tap Done |

## Security

- Your Google and Twilio secrets are stored on your hub, not in this code. Hubitat doesn't encrypt them, so protect the hub with a login and keep hub backups private.
- Use a Twilio API Key rather than your Auth Token. You can delete a key without affecting anything else.
- The only page this app exposes is the Google sign-in return address. It needs a one-time code that works once and expires after an hour.
- Removing the app doesn't cancel its access at Google, because that would also sign out other apps on the same Google project. To cancel it, go to <https://myaccount.google.com/connections>.

## License

GPL-3.0. See `LICENSE`.

## Changelog

- **1.2.2** (2027-01-01) - App 1.2.2, driver 1.1.0: much quieter logs, with a Logging choice on each thermostat.
- **1.2.1** (2026-12-28) - App 1.2.1, driver 1.0.1. Fixes regular updates being cancelled by one-off ones, temperatures ignored while a mode change was being retried, and repeated events for unchanged numbers. Fewer hub database writes, updates spaced under Google's limit, sign-in links expire after an hour.
- **1.2.0** (2026-12-28) - App 1.2.0: choose which texts are sent, custom wording, wait time, reminders, maximum per hour or day, quiet hours. Removed Hubitat notification devices. Driver unchanged.
- **1.1.0** (2026-12-28) - App 1.1.0: alerts by text message through Twilio, with a test button. Driver unchanged.
- **1.0.0** (2026-12-28) - Initial release: app 1.0.0, driver 1.0.0

The installed version is shown at the bottom of the app page, and as `driverVersion` under Data on each thermostat's device page.
