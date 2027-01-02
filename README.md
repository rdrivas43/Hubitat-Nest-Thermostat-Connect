# Nest Thermostat Connect for Hubitat

**Current version:** 1.4.0 (app 1.4.0, driver 1.2.1). See [Changelog](#changelog).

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
| Wait before texting | A problem that clears up in this time isn't texted. Failed changes and house alerts (section 8) are always texted right away | 5 minutes |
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

## Good to know

- **Updates:** changes made at the thermostat or in Google Home show up within about a minute. Changes made from Hubitat show right away.
- **Limits:** Google allows 5 commands a minute and 100 an hour per thermostat. The app combines quick temperature changes and retries when Google says to slow down.
- **Eco:** Google rejects temperature changes during Eco. The app ignores them unless you turn on "Turn Eco off when Hubitat changes a temperature". Choosing a mode always ends Eco. While Eco is on, the setpoints shown are the Eco temperatures.
- **Setpoints follow the mode:** in heat mode only the heating setpoint can change, in cool mode only the cooling one. In auto the two must be at least 3 °F (1.5 °C) apart.
- **Fan "on" is a timer.** It runs for the time set in the device preferences (15 minutes by default), then returns to auto.
- **Not offered by Google's API:** schedules, emergency heat, changing the Eco temperatures, and separate Nest Temperature Sensor readings.

## Watch the house (section 8)

Needs text alerts. Both are off until you turn them on.

- **Too cold:** texts you when the temperature drops below the one you choose. It's over when the house is a full degree above it.
- **Heat isn't warming the house:** texts you when the heat has been running for a while (90 minutes unless changed), the house hasn't gained about 1 °F (0.5 °C), and it's at least 2 °F (1 °C) below the set temperature. Use a longer time for slow heat such as radiant floors.

These are sent right away, even in quiet hours or after the maximum is reached, unless you turn that off.

**Keep a separate sensor alert as a backup.** These alerts need Google, the internet and power at the house.

## Temperature limits (section 9)

Set a lowest and highest heat and cool setting. A setting outside them is put back at the next update, at most once every 3 minutes, whoever changed it, Hubitat rules included. This doesn't stop anyone from turning the thermostat off or switching on Eco.

## Instant updates (section 10, optional)

Normally the app asks Google for changes every minute. With instant updates Google sends them as they happen. Google may charge for Pub/Sub above its free allowance; a few thermostats use very little.

1. In [Google Cloud Pub/Sub](https://console.cloud.google.com/cloudpubsub/topic/list), select this hub's Google Cloud project and click **Create topic**. Name it `nest-events` and untick **Add a default subscription**.
2. On the topic's page, click **Add principal**. Enter `sdm-publisher@googlegroups.com`, choose the role **Pub/Sub Publisher** and save.
3. Copy the full topic name, like `projects/your-project/topics/nest-events`.
4. In the [Device Access Console](https://console.nest.google.com/device-access), open this hub's project, choose **Enable events with Pub/Sub topic** and paste the topic name.
5. In the Hubitat app, section 10, turn on instant updates and copy the push endpoint URL.
6. Back in Pub/Sub, open the topic and click **Create subscription**. Choose **Push**, paste the URL and create it.
7. In the Hubitat app, tap **Refresh thermostat list**, then **Done**.

Change the temperature at the thermostat to test it. Section 10 shows when the last change arrived. Once it works, you can set the regular updates to every 5 or 10 minutes. They stay on as a backup, but temperature limits and house alerts can then react more slowly if an instant update is missed.

If Nest Camera Stream uses the same Device Access project, changing that project's topic can affect it.

## Logging

On each thermostat's device page, under **Preferences**:

- **Log changes:** on or off.
- **How often to log:** right away, or at most every 5 minutes up to once a day. With a time chosen, everything that changed is logged on one line with its latest value, and nothing is logged if nothing changed.
- **Log: ...** a switch for each item: temperature, humidity, mode, Eco, setpoints, heating/cooling/idle, fan, online/offline and Google connection. Turn on as many as you like. Mode, Eco, heating and cooling setpoints and fan start on.

Warnings are always logged, and every change still shows under **Events**.

The app logs real problems only. To see everything it does, turn on **Debug logging** in section 4; it turns itself off after 30 minutes.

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
- The app has two addresses that can be reached from outside, and both need the app's access code. The Google sign-in return address also needs a one-time code that expires after an hour. The instant updates address does nothing unless you turn that on. Keep its URL private. It has its own key. If it was exposed, tap **Replace address** in section 10 and paste the new one into Pub/Sub. An address set up before 1.4.0 has no key and keeps working until you replace it the same way.
- Removing the app doesn't cancel its access at Google, because that would also sign out other apps on the same Google project. To cancel it, go to <https://myaccount.google.com/connections>.

## License

GPL-3.0. See `LICENSE`.

## Changelog

- **1.4.0** (2027-01-01) - App 1.4.0. The instant updates address has its own key and can be replaced. Changes wait at most 10 seconds for Google instead of 20. Driver unchanged.
- **1.3.1** (2027-01-01) - Driver 1.2.1: a separate switch for each logged item, so you can choose several. App unchanged.
- **1.3.0** (2027-01-01) - App 1.3.0, driver 1.2.0.
  - New: low temperature and "heat not working" texts, temperature limits, optional instant updates, last update time, a check before a thermostat is removed, minimum temperature change, and a choice of what each device logs and how often.
  - Fixed: tapping Done cancelled waiting retries; changes Google refused weren't texted; outages took too long to notice with slower updates; the status was reset during an outage; outdated "couldn't be sent" texts.
  - Security and performance: phone numbers masked in every log line, test texts limited, changed Google credentials pointed out, devices updated only when something changed.
- **1.2.2** (2027-01-01) - App 1.2.2, driver 1.1.0: much quieter logs, with a Logging choice on each thermostat.
- **1.2.1** (2026-12-28) - App 1.2.1, driver 1.0.1. Fixes regular updates being cancelled by one-off ones, temperatures ignored while a mode change was being retried, and repeated events for unchanged numbers. Fewer hub database writes, updates spaced under Google's limit, sign-in links expire after an hour.
- **1.2.0** (2026-12-28) - App 1.2.0: choose which texts are sent, custom wording, wait time, reminders, maximum per hour or day, quiet hours. Removed Hubitat notification devices. Driver unchanged.
- **1.1.0** (2026-12-28) - App 1.1.0: alerts by text message through Twilio, with a test button. Driver unchanged.
- **1.0.0** (2026-12-28) - Initial release: app 1.0.0, driver 1.0.0

The installed version is shown at the bottom of the app page, and as `driverVersion` under Data on each thermostat's device page.
