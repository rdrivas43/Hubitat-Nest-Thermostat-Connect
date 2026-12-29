# Nest Thermostat Connect for Hubitat

**Current version:** 1.1.0 (app 1.1.0, driver 1.0.0). See [Changelog](#changelog).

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

## Alerts

In section 5 of the app you can send alerts to Hubitat notification devices, by text message through [Twilio](https://www.twilio.com), or both. Alerts go out when a thermostat goes offline or comes back, when Google sign-in stops working, when Google can't be reached, and when a change from Hubitat couldn't be sent after several tries.

For text messages, turn on **Send text messages with Twilio** and enter:

| Setting | Value |
|---|---|
| Account SID | Starts with `AC`, from the Twilio Console |
| API Key SID | Starts with `SK`. Recommended; leave it blank to use the Auth Token instead |
| API Key Secret | The key's secret, or your Auth Token if you left the API Key SID blank |
| From | Your Twilio number (`+16175551234`) or a Messaging Service SID (`MG...`) |
| Send to | One or more numbers, separated by commas |

Then tap **Send a test alert** and reopen the page after a minute to see whether it was delivered.

- Texts start with the hub's name, so you can tell which home they're from.
- Texts stop after 10 alerts in an hour, so a thermostat that keeps dropping out doesn't run up your bill. Hubitat notifications continue.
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

## Troubleshooting

| Problem | Fix |
|---|---|
| "OAuth is not enabled" | Do Install step 3, then reopen the app |
| "Can't link to ..." on Google's page | The OAuth Client ID in the Device Access console doesn't match the one in the app |
| Sign-in expires every 7 days | In Google Auth Platform > Audience, publish the app to "In production" |
| No thermostats found | Re-authorize and switch the thermostats on; check they are in the Google Home app under this account |
| Device not created | Install the driver, then open the app and tap Done |

## License

GPL-3.0. See `LICENSE`.

## Changelog

- **1.1.0** (2026-12-28) - App 1.1.0: alerts by text message through Twilio, with a test button. Driver unchanged.
- **1.0.0** (2026-12-28) - Initial release: app 1.0.0, driver 1.0.0

The installed version is shown at the bottom of the app page, and as `driverVersion` under Data on each thermostat's device page.
