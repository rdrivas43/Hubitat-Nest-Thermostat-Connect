/**
 *  Nest Thermostat Connect for Hubitat
 *  https://github.com/rdrivas43/Hubitat-Nest-Thermostat-Connect
 *  License: GPL-3.0
 *
 *  Version: 1.4.0
 *  Changelog:
 *    1.4.0 (2027-01-01) - Instant updates have their own secret key, and a button replaces the address if it
 *                         was exposed. An address set up before 1.4.0 keeps working until you replace it.
 *                         Changes wait at most 10 seconds for Google instead of 20, so one slow answer
 *                         holds up the rest for less time. Use with driver 1.2.1.
 *    1.3.0 (2027-01-01) - New: low temperature and "heat not working" texts, temperature limits, optional
 *                         instant updates (Google Pub/Sub), last update time, a check before a thermostat
 *                         is removed, minimum temperature change.
 *                         Fixes: tapping Done no longer cancels waiting retries; changes Google refuses are
 *                         texted too; Google outages are noticed in about 5 minutes at any update setting;
 *                         Done no longer resets the status during an outage; "couldn't be sent" texts are
 *                         dropped if a later change worked. Phone numbers are masked in every log line,
 *                         test texts are limited, and changed Google credentials are pointed out.
 *                         Devices are only touched when something changed. Use with driver 1.2.0.
 *    1.2.2 (2027-01-01) - Quieter logs: short Google hiccups, retries and startup are only logged with
 *                         debug logging on. Problems that last are still logged. Use with driver 1.1.0.
 *    1.2.1 (2026-12-28) - Fix: one-off updates could cancel the regular ones, because both used the same
 *                         timer name. Fix: a temperature sent while a mode change is being retried now
 *                         waits for it. Fix: retries are dropped for thermostats removed from this hub.
 *                         Runs one job at a time; fewer hub database writes; updates are spaced to stay
 *                         under Google's limit; sign-in links expire after an hour. Use with driver 1.0.1.
 *    1.2.0 (2026-12-28) - Choose which texts are sent, write your own wording with placeholders, wait before
 *                         alerting, reminders, maximum per hour or day, quiet hours. Removed Hubitat
 *                         notification devices: alerts go out by text only. Driver unchanged (1.0.0).
 *    1.1.0 (2026-12-28) - Alerts by text message through Twilio, with retries, a delivery check, a test
 *                         button and a limit of 10 alerts an hour. Driver unchanged (1.0.0).
 *    1.0.0 (2026-12-28) - Initial release: Google sign-in, thermostat discovery, mode, setpoints,
 *                         Eco, fan timer, humidity, HVAC state, offline / sign-in alerts.
 *
 *  Connects Nest thermostats (including the Nest Learning Thermostat, 4th gen) to Hubitat through
 *  Google's Smart Device Management (SDM) API. This is a cloud connection: no internet, no control.
 *
 *  Requirements:
 *    - Google Device Access project and OAuth client (the ones used by "Nest Camera Stream" work)
 *    - OAuth client redirect URI: https://cloud.hubitat.com/oauth/stateredirect
 *    - The "Nest Thermostat Connect Device" driver
 *    - OAuth enabled for this app (Apps Code > OAuth > Enable)
 *
 *  Google's limits: https://developers.google.com/nest/device-access/project/limits
 *    5 commands a minute and 100 an hour per thermostat; 5 device-list reads a minute per account.
 */

import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import groovy.transform.Field
import java.util.concurrent.ConcurrentHashMap

@Field static final String APP_VERSION  = "1.4.0"
@Field static final String APP_NAME     = "Nest Thermostat Connect"
@Field static final String CHILD_DRIVER = "Nest Thermostat Connect Device"
@Field static final String NAMESPACE    = "rdrcode"
@Field static final String DNI_PREFIX   = "nesttstat-"
@Field static final String SDM_BASE     = "https://smartdevicemanagement.googleapis.com"
@Field static final String TOKEN_URI    = "https://oauth2.googleapis.com/token"
@Field static final String REDIRECT     = "https://cloud.hubitat.com/oauth/stateredirect"
@Field static final String SDM_SCOPE    = "https://www.googleapis.com/auth/sdm.service"
@Field static final String TRAIT        = "sdm.devices.traits."
@Field static final String COMMAND      = "sdm.devices.commands."
@Field static final int HTTP_TIMEOUT    = 20      // seconds
@Field static final int COMMAND_TIMEOUT = 10      // seconds; everything else waits while a change is sent
@Field static final int RETRY_SECONDS   = 65      // just over Google's one-minute window
@Field static final int MAX_ATTEMPTS    = 4
@Field static final int FAILS_TO_ALERT  = 5       // failed updates in a row
@Field static final List SMS_RETRY      = [60, 300, 900]  // seconds before each retry of a failed text
@Field static final BigDecimal MIN_C    = 9.0     // Nest's range: 9-32 C / 50-90 F
@Field static final BigDecimal MAX_C    = 32.23
@Field static final Map TEXT_TYPES = [
    offline  : "Thermostat goes offline",
    online   : "Thermostat is back online",
    signin   : "Google sign-in stops working",
    google   : "Google can't be reached",
    recovered: "Google is working again",
    command  : "A change from Hubitat couldn't be sent"]
// Switched on and off in section 8 rather than in the "Send a text when" list
@Field static final Map HOUSE_TEXTS = [
    cold     : "Low temperature",
    coldover : "Low temperature is over",
    noheat   : "Heat isn't warming the house",
    heatover : "Heat problem is over"]
// Which text says that a problem is over
@Field static final Map OVER_TEXT = [offline: "online", signin: "recovered", google: "recovered", cold: "coldover", noheat: "heatover"]
@Field static final Map TEXT_DEFAULTS = [
    offline  : "%hub%: %thermostat% %reason%. Last temperature %temp%.",
    online   : "%hub%: %thermostat% is back online.",
    signin   : "%hub%: Google sign-in for the Nest thermostats has expired. Open Nest Thermostat Connect in Hubitat and tap Re-authorize.",
    google   : "%hub%: Hubitat can't reach the Nest thermostats through Google. They keep running on their own.",
    recovered: "%hub%: The Nest thermostats are connected to Google again.",
    command  : "%hub%: The %reason% change for %thermostat% could not be sent.",
    cold     : "%hub%: LOW TEMPERATURE. %thermostat% %reason%. It is %temp%, set to %setpoint%.",
    coldover : "%hub%: %thermostat% has warmed back up to %temp%.",
    noheat   : "%hub%: CHECK THE HEAT. %thermostat% %reason%. It is %temp%, set to %setpoint%.",
    heatover : "%hub%: %thermostat% is warming up again or has stopped heating. It is %temp%."]
// Setpoint changes waiting to be sent, so dragging a slider sends one command
@Field static ConcurrentHashMap<String, BigDecimal> pendingTemps = new ConcurrentHashMap<>()
// Short-lived notes kept in memory, to save hub database writes. Losing them in a reboot does no harm.
@Field static ConcurrentHashMap<String, Object> memory = new ConcurrentHashMap<>()

definition(
    name: "Nest Thermostat Connect",
    namespace: "rdrcode",
    author: "RDR",
    description: "Control Nest thermostats (including the 4th gen Learning Thermostat) from Hubitat",
    category: "Climate Control",
    iconUrl: "",
    iconX2Url: "",
    oauth: true,
    singleInstance: true,
    singleThreaded: true,     // updates, commands and alerts share saved data
    importUrl: "https://raw.githubusercontent.com/rdrivas43/Hubitat-Nest-Thermostat-Connect/main/NestThermostat-App.groovy"
)

preferences {
    page(name: "mainPage")
}

mappings {
    path("/handleAuth") { action: [GET: "handleAuth"] }
    path("/nestEvent") { action: [POST: "handleEvent"] }
}

/* ------------------------------------------------------------------ */
/*  Setup page                                                         */
/* ------------------------------------------------------------------ */

def mainPage() {
    if (app.getInstallationState() != "COMPLETE") {
        return dynamicPage(name: "mainPage", title: APP_NAME, install: true, uninstall: true) {
            section { paragraph "Tap <b>Done</b> to install the app, then open it again from the <i>Apps</i> page to set it up." }
        }
    }
    if (!state.accessToken) {
        try {
            createAccessToken()
        } catch (e) {
            return dynamicPage(name: "mainPage", title: APP_NAME, install: true, uninstall: true) {
                section {
                    paragraph "<b>OAuth is not enabled for this app.</b> Go to <i>Apps Code</i>, open <i>${APP_NAME}</i>, " +
                              "click <i>OAuth</i>, then <i>Enable OAuth in App</i>, save, and reopen this page."
                }
            }
        }
    }

    if (!state.pushKey) {
        state.pushKey = newSecret()
        // Instant updates from before 1.4.0 use an address without a key. Keep it working until it's replaced.
        state.pushKeyOptional = settings.pushEnabled == true
    }

    dynamicPage(name: "mainPage", title: APP_NAME, install: true, uninstall: true) {
        section("1. Google credentials") {
            input "projectId", "text", title: "Device Access Project ID", required: true, submitOnChange: true
            input "clientId", "text", title: "OAuth Client ID", required: true, submitOnChange: true
            input "clientSecret", "password", title: "OAuth Client Secret", required: true, submitOnChange: true
            paragraph "<small>Already using Nest Camera Stream? Enter the same three values here. " +
                      "The OAuth client must list this redirect URI: <code>${REDIRECT}</code></small>"
        }

        if (settings.projectId && settings.clientId && settings.clientSecret) {
            section("2. Authorize") {
                if (atomicState.refreshToken && atomicState.authFor && atomicState.authFor != credentialsId()) {
                    paragraph "<span style='color:red'>✖ The Project ID or Client ID changed since you connected. Tap Re-authorize to use the new ones.</span>"
                } else if (atomicState.refreshToken && atomicState.authError) {
                    paragraph "<span style='color:red'>✖ ${esc(atomicState.authError)}</span>"
                } else if (atomicState.refreshToken) {
                    paragraph "<span style='color:green'>✔ Connected to Google</span><br><small>Last update: ${esc(lastUpdateText())}</small>"
                } else {
                    paragraph "Not connected yet."
                }
                href url: authUrl(), style: "external", required: false,
                     title: atomicState.refreshToken ? "Re-authorize with Google" : "Authorize with Google",
                     description: "Turn on every thermostat you want, and leave any cameras that are already on switched on."
            }
        }

        if (atomicState.refreshToken) {
            section("3. Thermostats") {
                input "discover", "button", title: "Refresh thermostat list"
                if (atomicState.discoverError) paragraph "<span style='color:red'>${esc(atomicState.discoverError)}</span>"
                Map known = atomicState.known ?: [:]
                if (known) {
                    input "selected", "enum", title: "Thermostats to add to this hub", options: known,
                          multiple: true, required: false, submitOnChange: true
                    List removing = removedDevices()
                    if (removing) {
                        paragraph "<span style='color:red'><b>This will delete: ${esc(removing*.displayName.join(', '))}.</b> " +
                                  "Rules and dashboards that use it will stop working.</span>"
                        input "confirmRemove", "bool", title: "Yes, delete it when I tap Done (otherwise it stays)", defaultValue: false, submitOnChange: true
                    }
                } else {
                    paragraph "No thermostats found yet. Tap <i>Refresh thermostat list</i>."
                }
                (settings.selected ?: []).each { id ->
                    Map t = snapshot(id as String)
                    if (t) paragraph "<small><b>${esc(known[id])}</b>: ${esc(summary(t))}</small>"
                }
            }
            section("4. Options") {
                input "pollMinutes", "enum", title: "Get updates from Google every",
                      options: ["1": "1 minute", "5": "5 minutes", "10": "10 minutes"], defaultValue: "1", required: true
                input "exitEco", "bool", defaultValue: false,
                      title: "Turn Eco off when Hubitat changes a temperature (otherwise the change is ignored during Eco)"
                input "tempStep", "enum", title: "Update the temperature in Hubitat when it changes by", defaultValue: "0.1", required: true,
                      options: ["0.1": "0.1° (every change)", "0.5": "0.5°", "1": "1°"]
                input "logEnable", "bool", title: "Debug logging (turns off after 30 minutes)", defaultValue: false
            }
        }

        section("5. Text alerts") {
            input "twilioEnabled", "bool", title: "Send text alerts with Twilio", defaultValue: false, submitOnChange: true
            if (settings.twilioEnabled) {
                input "twilioSid", "text", title: "Account SID (starts with AC)", required: true, submitOnChange: true
                input "twilioKeySid", "text", title: "API Key SID (starts with SK). Recommended; leave blank to use the Auth Token", required: false, submitOnChange: true
                input "twilioToken", "password", title: "API Key Secret (or Auth Token if there's no API Key)", required: true, submitOnChange: true
                input "twilioFrom", "text", title: "From: Twilio number (+16175551234) or Messaging Service SID (MG...)", required: true, submitOnChange: true
                input "twilioTo", "text", title: "Send to (+16175551234, separate several with commas)", required: true, submitOnChange: true
                twilioProblems().each { paragraph "<span style='color:red'>Check: ${esc(it)}</span>" }
                input "testAlert", "button", title: "Send a test text"
                if (atomicState.testNote) paragraph "<small>${esc(atomicState.testNote)}</small>"
                recipients().each { to ->
                    String r = atomicState.smsResults?.get(to)
                    if (r) paragraph "<small>Last text to ${esc(mask(to))}: ${esc(r)}</small>"
                }
            }
        }
        if (settings.twilioEnabled) {
            section("6. When to text") {
                input "textTypes", "enum", title: "Send a text when", options: TEXT_TYPES, multiple: true, required: true,
                      defaultValue: TEXT_TYPES.keySet() as List, submitOnChange: true
                input "waitMinutes", "number", title: "Wait this many minutes before texting about a problem (0 = right away)",
                      description: "If it clears up in that time, no text is sent", defaultValue: 5, range: "0..1440"
                input "remindMinutes", "enum", title: "While the problem lasts, remind me", defaultValue: "0",
                      options: ["0": "Never, one text only", "15": "Every 15 minutes", "30": "Every 30 minutes", "60": "Every hour",
                                "120": "Every 2 hours", "240": "Every 4 hours", "720": "Every 12 hours", "1440": "Every day"], submitOnChange: true
                if ((settings.remindMinutes ?: "0") != "0") {
                    input "maxReminders", "number", title: "Stop after this many reminders (0 = keep going)", defaultValue: 3, range: "0..100"
                }
                input "maxTexts", "number", title: "Maximum alerts", description: "Protects your Twilio bill", defaultValue: 10, range: "1..500", width: 6
                input "maxPeriod", "enum", title: "per", options: ["hour": "hour", "day": "day"], defaultValue: "hour", width: 6
                input "quietFrom", "time", title: "Quiet hours start (optional)", required: false, width: 6
                input "quietTo", "time", title: "Quiet hours end", required: false, width: 6
                paragraph "<small>Problems that are still there when quiet hours end are texted then.</small>"
            }
            section("7. What the texts say") {
                paragraph "<small>Leave a box blank to use the standard wording. You can use: <b>%hub%</b>, <b>%thermostat%</b>, <b>%reason%</b>, " +
                          "<b>%temp%</b>, <b>%humidity%</b>, <b>%mode%</b>, <b>%setpoint%</b> (last known readings), <b>%duration%</b> (how long it has lasted), " +
                          "<b>%count%</b> (text number for this problem), <b>%time%</b>, <b>%date%</b>.</small>"
                (TEXT_TYPES + HOUSE_TEXTS).each { type, title ->
                    if (!wantsText(type)) return
                    input "text_${type}".toString(), "text", title: title, description: TEXT_DEFAULTS[type], required: false, submitOnChange: true
                    paragraph "<small>Preview: ${esc(buildText(type, sampleProblem(type)))}</small>"
                }
            }
        }

        if (atomicState.refreshToken) {
            String deg = "°${location.temperatureScale}"
            section("8. Watch the house") {
                if (!settings.twilioEnabled) {
                    paragraph "Turn on text alerts in section 5 to use this."
                } else {
                    input "coldEnabled", "bool", title: "Text me when the house gets too cold", defaultValue: false, submitOnChange: true
                    if (settings.coldEnabled) {
                        input "lowTemp", "decimal", title: "Too cold is below (${deg})", required: true, defaultValue: usesF() ? 55 : 13
                    }
                    input "noHeatEnabled", "bool", title: "Text me when the heat is running but the house isn't warming up", defaultValue: false, submitOnChange: true
                    if (settings.noHeatEnabled) {
                        input "noHeatMinutes", "number", title: "After this many minutes of heating without getting warmer", defaultValue: 90, range: "30..600", required: true
                        paragraph "<small>Only counts while the house is at least ${usesF() ? '2°F' : '1°C'} below the set temperature. Use a longer time for slow heat, such as radiant floors.</small>"
                    }
                    if (settings.coldEnabled || settings.noHeatEnabled) {
                        input "quietUrgent", "bool", title: "Send these right away, even in quiet hours or after the maximum is reached", defaultValue: true
                    }
                    paragraph "<small>These need Google, the internet and power at the house. Keep a separate sensor alert as a backup.</small>"
                }
            }
            section("9. Temperature limits") {
                input "limitsEnabled", "bool", title: "Keep the set temperatures within limits", defaultValue: false, submitOnChange: true
                if (settings.limitsEnabled) {
                    input "heatMin", "decimal", title: "Lowest heat setting (${deg})", required: false, width: 6, submitOnChange: true
                    input "heatMax", "decimal", title: "Highest heat setting (${deg})", required: false, width: 6, submitOnChange: true
                    input "coolMin", "decimal", title: "Lowest cool setting (${deg})", required: false, width: 6, submitOnChange: true
                    input "coolMax", "decimal", title: "Highest cool setting (${deg})", required: false, width: 6, submitOnChange: true
                    String wrong = limitsProblem()
                    if (wrong) paragraph "<span style='color:red'>Limits are not in use: ${esc(wrong)}</span>"
                    paragraph "<small>Blank means no limit. A setting outside the limits is put back at the next update, whoever changed it, " +
                              "Hubitat rules included. This doesn't stop anyone from turning the thermostat off or switching on Eco.</small>"
                }
            }
            section("10. Instant updates (optional)") {
                input "pushEnabled", "bool", title: "Let Google send changes as they happen", defaultValue: false, submitOnChange: true
                if (settings.pushEnabled) {
                    paragraph "Needs extra setup in Google Cloud: see <i>Instant updates</i> in the README. Use this as the push endpoint URL:<br>" +
                              "<code style='word-break:break-all'>${esc(pushUrl())}</code><br><small>Keep this address private: it contains this app's access code.</small>"
                    if (state.pushKeyOptional) {
                        paragraph "<span style='color:#c47a00'>The address in Pub/Sub is from an older version and still works. " +
                                  "To protect it with its own key, tap Replace address, then paste the new one into your Pub/Sub subscription.</span>"
                    }
                    if (((state.confirmPushKey ?: 0) as long) > now() - 120000L) {
                        paragraph "<b>Replace the address?</b> Instant updates stop until you paste the new one into Pub/Sub. Regular updates carry on."
                        input "pushKeyYes", "button", title: "Yes, replace it"
                        input "pushKeyNo", "button", title: "Cancel"
                    } else {
                        input "pushKeyNew", "button", title: "Replace address"
                    }
                    Object last = recall("lastEvent")
                    paragraph "<small>Last change received from Google: ${last ? esc(stamp(last as long)) : 'none since the hub started'}</small>"
                }
            }
        }

        section { paragraph "<small>${APP_NAME} v${APP_VERSION}</small>" }
    }
}

private String summary(Map t) {
    if (!t.online) return "offline"
    String s = "${toHub(t.ambientC, 1)}°${location.temperatureScale}, ${hubMode(t.mode)}"
    if (t.eco) s += " (Eco)"
    return "${s}, ${operatingState(t)}"
}

def appButtonHandler(btn) {
    if (btn == "discover") discoverThermostats()
    if (btn == "testAlert") sendTestText()
    if (btn == "pushKeyNew") state.confirmPushKey = now()
    if (btn == "pushKeyNo") state.remove("confirmPushKey")
    if (btn == "pushKeyYes") {
        state.remove("confirmPushKey")
        replacePushAddress()
    }
}

private String newSecret() { return UUID.randomUUID().toString().replace("-", "") }

// New key and new access code, so nothing in the old address works any more
private void replacePushAddress() {
    state.pushKey = newSecret()
    state.pushKeyOptional = false
    try {
        state.accessToken = createAccessToken()
    } catch (e) { log.warn "${APP_NAME}: couldn't replace the access code: ${e.message}" }
    log.warn "${APP_NAME}: the instant updates address was replaced. Paste the new one into Google Pub/Sub."
}

private void sendTestText() {
    List problems = twilioProblems()
    List tests = (recall("tests") ?: []).findAll { (it as long) > now() - 3600000L }
    if (problems) {
        atomicState.testNote = "Not sent: ${problems.join('; ')}".toString()
    } else if (tests && now() - (tests[-1] as long) < 30000L) {
        atomicState.testNote = "Not sent: wait 30 seconds between test texts."
    } else if (tests.size() >= 10) {
        atomicState.testNote = "Not sent: 10 test texts in the last hour is the most."
    } else {
        remember("tests", tests + [now()])
        atomicState.testNote = "Test sent at ${stamp(now())}. Reopen this page in a minute to see if it was delivered.".toString()
        sendText("TEST - " + buildText("offline", sampleProblem("offline")))
    }
}

private void remember(String key, Object value) { memory.put("${app.id}:${key}".toString(), value) }
private Object recall(String key) { return memory.get("${app.id}:${key}".toString()) }
private void forget(String key) { memory.remove("${app.id}:${key}".toString()) }

private String stamp(long ms) { return new Date(ms).format("MMM d h:mm a", location.timeZone) }

private String lastUpdateText() {
    Object last = recall("lastGood")
    String text = last ? stamp(last as long) : "none since the hub started"
    int fails = (atomicState.pollFails ?: 0) as int
    return fails ? "${text} (the last ${fails >= FAILS_TO_ALERT ? 'few tries' : 'try'} failed)" : text
}

/* ------------------------------------------------------------------ */
/*  Lifecycle                                                          */
/* ------------------------------------------------------------------ */

def installed() { initialize() }

def updated() {
    // Only the timers set up again below. Retries and texts that are waiting must survive tapping Done.
    ["regularPoll", "pollGoogle", "logsOff"].each { unschedule(it) }
    initialize()
}

def uninstalled() {
    // Google access is deliberately not revoked: revoking would also sign out other apps
    // that use the same OAuth client, such as Nest Camera Stream.
    getChildDevices().each { deleteChildDevice(it.deviceNetworkId) }
}

def initialize() {
    logDebug "${APP_NAME} v${APP_VERSION} initialized"
    if (keepUnconfirmed()) return
    syncChildDevices()
    ids().each { forget("shown:${it}".toString()) }   // bring the devices fully up to date once
    setChildStatus(currentStatus())
    startPolling()
    app.removeSetting("notifyDevices")   // used up to 1.1.0
    // Forget thermostats that are no longer on this hub, and numbers that are no longer texted
    atomicState.problems = (atomicState.problems ?: [:]).findAll { k, p -> !p.id || ids().contains(p.id) }
    atomicState.snaps = (atomicState.snaps ?: [:]).findAll { k, v -> ids().contains(k) }
    atomicState.latest = (atomicState.latest ?: [:]).findAll { k, v -> ids().contains(k.tokenize(":")[0]) }
    atomicState.smsResults = (atomicState.smsResults ?: [:]).findAll { k, v -> recipients().contains(k) }
    atomicState.heatWatch = (atomicState.heatWatch ?: [:]).findAll { k, v -> ids().contains(k) }
    atomicState.testNote = null
    runIn(3, "checkProblems")
    if (settings.logEnable) runIn(1800, "logsOff")
}

private String currentStatus() {
    if (atomicState.authError) return "re-authorization needed"
    if (!atomicState.refreshToken) return "not connected"
    return ((atomicState.pollFails ?: 0) as int) >= FAILS_TO_ALERT ? "Google unreachable" : "ok"
}

private List removedDevices() {
    List keep = ids().collect { dni(it as String) }
    return getChildDevices().findAll { !keep.contains(it.deviceNetworkId) }
}

// A thermostat was unticked without confirming: tick it again, then start over with the corrected list
private boolean keepUnconfirmed() {
    boolean confirmed = settings.confirmRemove == true
    List removing = removedDevices()
    app.removeSetting("confirmRemove")
    if (!removing || confirmed) return false
    log.warn "${APP_NAME}: kept ${removing*.displayName.join(', ')}. To delete, untick it and confirm on the app page."
    app.updateSetting("selected", [type: "enum", value: ids() + removing.collect { idOf(it.deviceNetworkId) }])
    runIn(1, "restart")
    return true
}

def restart() {
    // If the list couldn't be corrected, leave every device alone rather than delete one
    if (removedDevices()) {
        log.error "${APP_NAME}: couldn't restore the thermostat list. Open the app, check section 3 and tap Done."
        startPolling()
    } else {
        initialize()
    }
}

private void startPolling() {
    if (!atomicState.refreshToken) return
    // Random second, so two hubs on one Google account don't ask at the same moment
    int sec = new Random().nextInt(50) + 5
    String every = settings.pollMinutes ?: "1"
    schedule(every == "1" ? "${sec} * * * * ?" : "${sec} 0/${every} * * * ?", "regularPoll")
    runIn(2, "pollGoogle")
}

def logsOff() {
    app.updateSetting("logEnable", [value: "false", type: "bool"])
    log.info "${APP_NAME}: debug logging turned off"
}

private void syncChildDevices() {
    List ids = (settings.selected ?: []) as List
    Set wanted = ids.collect { dni(it as String) } as Set
    getChildDevices().each { d ->
        if (!wanted.contains(d.deviceNetworkId)) {
            log.info "Removing ${d.displayName}"
            deleteChildDevice(d.deviceNetworkId)
        }
    }
    ids.each { id ->
        if (getChildDevice(dni(id as String))) return
        String label = atomicState.known?.get(id) ?: "Nest Thermostat"
        try {
            addChildDevice(NAMESPACE, CHILD_DRIVER, dni(id as String), [name: CHILD_DRIVER, label: label, isComponent: false])
        } catch (e) {
            log.error "Couldn't create a device for ${label}. Is the '${CHILD_DRIVER}' driver installed? ${e.message}"
        }
    }
}

private List ids() { return (settings.selected ?: []) as List }
private String dni(String id) { return DNI_PREFIX + id }
private String idOf(String dni) { return dni.substring(DNI_PREFIX.length()) }
private String nameOf(String id) { return getChildDevice(dni(id))?.displayName ?: atomicState.known?.get(id) ?: "Nest thermostat" }

private void setChildStatus(String v) {
    getChildDevices().each { it.applyEvents([[name: "status", value: v]]) }
}

/* ------------------------------------------------------------------ */
/*  Google OAuth                                                       */
/* ------------------------------------------------------------------ */

private String enc(String s) { return URLEncoder.encode(s, "UTF-8") }

private String authUrl() {
    // One-time code so the callback only accepts sign-ins started here. Kept short because
    // Hubitat's cloud relay rejects long callback URLs.
    if (!nonceValid()) {
        atomicState.oauthNonce = UUID.randomUUID().toString().replace("-", "").take(16)
        atomicState.oauthNonceAt = now()
    }
    String st = "${getHubUID()}/apps/${app.id}/handleAuth?access_token=${state.accessToken}&nonce=${atomicState.oauthNonce}"
    return "https://nestservices.google.com/partnerconnections/${enc(settings.projectId.trim())}/auth" +
           "?redirect_uri=${enc(REDIRECT)}" +
           "&access_type=offline&prompt=consent" +
           "&client_id=${enc(settings.clientId.trim())}" +
           "&response_type=code" +
           "&scope=${enc(SDM_SCOPE)}" +
           "&state=${enc(st)}"
}

private boolean nonceValid() {
    return atomicState.oauthNonce && now() - ((atomicState.oauthNonceAt ?: 0) as long) < 3600000L
}

def handleAuth() {
    if (!nonceValid() || params.nonce != atomicState.oauthNonce) {
        log.warn "Rejected a Google sign-in callback with a missing, used or expired code"
        return htmlPage(403, "Authorization failed", "This sign-in link is invalid, expired or was already used. Reopen the app page in Hubitat and start again.")
    }
    atomicState.oauthNonce = null
    if (!params.code) {
        return htmlPage(400, "Authorization failed", "Google didn't return a code: ${params.error ?: 'unknown error'}")
    }
    try {
        postToken([code: params.code, grant_type: "authorization_code", redirect_uri: REDIRECT])
    } catch (e) {
        log.error "Google sign-in failed: ${errText(e)}"
        return htmlPage(500, "Authorization failed", errText(e))
    }
    discoverThermostats()   // Google needs one device list call to finish the authorization
    startPolling()
    return htmlPage(200, "Connected", "${APP_NAME} is connected to Google. Close this window and go back to the app in Hubitat.")
}

private void postToken(Map extra) {
    httpPost([uri: TOKEN_URI,
              requestContentType: "application/x-www-form-urlencoded",
              contentType: "application/json",
              timeout: HTTP_TIMEOUT,
              body: [client_id: settings.clientId.trim(), client_secret: settings.clientSecret.trim()] + extra]) { resp ->
        atomicState.googleToken = resp.data.access_token
        atomicState.googleTokenExpires = now() + ((resp.data.expires_in ?: 3600) as long) * 1000L
        if (resp.data.refresh_token) atomicState.refreshToken = resp.data.refresh_token
    }
    if (atomicState.nextTokenTry) atomicState.nextTokenTry = 0
    if (extra.code || !atomicState.authFor) atomicState.authFor = credentialsId()
    if (atomicState.authError) {
        atomicState.authError = null
        setChildStatus("ok")
        log.info "Google authorization restored"
        problemOver("signin")
    }
}

private String credentialsId() { return "${settings.projectId?.trim()}|${settings.clientId?.trim()}".toString() }

private boolean tokenValid(long marginMs) {
    return atomicState.googleToken && now() < ((atomicState.googleTokenExpires ?: 0) as long) - marginMs
}

// Returns null when there's no usable token (never an expired one)
private String googleToken() {
    if (!tokenValid(120000L) && atomicState.refreshToken && now() >= ((atomicState.nextTokenTry ?: 0) as long)) {
        try {
            postToken([refresh_token: atomicState.refreshToken, grant_type: "refresh_token"])
            logDebug "Google token refreshed"
        } catch (e) {
            int code = httpStatus(e)
            if (code == 400 || code == 401) {
                // Refresh token expired (7-day limit while the consent screen is in Testing) or access was removed
                atomicState.nextTokenTry = now() + 1800000L
                if (!atomicState.authError) {
                    atomicState.authError = "Google sign-in has expired. Re-authorize in the Hubitat app. (${errText(e)})".toString()
                    setChildStatus("re-authorization needed")
                    problem("signin", [type: "signin", reason: "Google sign-in has expired"])
                }
            } else {
                atomicState.nextTokenTry = now() + 20000L
                logDebug "Google token refresh failed (will retry): ${errText(e)}"
            }
        }
    }
    return tokenValid(0L) ? atomicState.googleToken : null
}

/* ------------------------------------------------------------------ */
/*  Reading from Google                                                */
/* ------------------------------------------------------------------ */

private String enterprise() { return "/v1/enterprises/${settings.projectId.trim()}" }

private def sdmGet(String path) {
    String token = googleToken()
    if (!token) throw new Exception(atomicState.authError ?: "no Google access token, try again in a minute")
    def out = null
    httpGet([uri: SDM_BASE, path: enterprise() + path, timeout: HTTP_TIMEOUT, contentType: "application/json",
             headers: [Authorization: "Bearer ${token}".toString()]]) { resp -> out = resp.data }
    return out
}

def discoverThermostats() {
    atomicState.discoverError = null
    try {
        List devices = (sdmGet("/devices")?.devices ?: []).findAll { isThermostat(it) }
        Map homes = [:]
        try {
            sdmGet("/structures")?.structures?.each { s ->
                homes[lastPart(s.name)] = plain(s.traits?.get("sdm.structures.traits.Info")?.customName)
            }
        } catch (e) { logDebug "Couldn't read home names: ${errText(e)}" }

        Map found = [:]
        devices.each { dev ->
            def room = dev.parentRelations ? dev.parentRelations[0] : null
            String label = dev.traits?.get(TRAIT + "Info")?.customName ?: room?.displayName ?: "Nest"
            label = plain(label)
            if (!label.toLowerCase().contains("thermostat")) label += " Thermostat"
            List parts = (room?.parent ?: "").toString().tokenize("/")
            int i = parts.indexOf("structures")
            String home = (i >= 0 && parts.size() > i + 1) ? homes[parts[i + 1]] : null
            found[lastPart(dev.name)] = home ? "${home} - ${label}".toString() : label
        }
        if (!found) {
            atomicState.discoverError = "Google returned no thermostats. Tap Re-authorize and switch on your thermostats on the Nest permissions screen."
            return
        }
        // Keep thermostats that are in use even if Google leaves them out this time
        Map old = (atomicState.known ?: [:]).findAll { k, v -> (settings.selected ?: []).contains(k) }
        atomicState.known = old + found
        saveSnapshots(devices)
        log.info "Found ${found.size()} Nest thermostat(s)"
    } catch (e) {
        atomicState.discoverError = "Couldn't list thermostats: ${errText(e)}".toString()
        log.error atomicState.discoverError
    }
}

// Called by the device's Refresh
def requestPoll() { pollSoon(1) }

// An extra update, at least 20 seconds after the last one to stay inside Google's list limit
private void pollSoon(int seconds) {
    long since = (now() - ((recall("lastPoll") ?: 0) as long)).intdiv(1000L)
    runIn(Math.max(seconds, Math.min(20, 20 - since) as int), "pollGoogle")
}

// Its own name on purpose: runIn("pollGoogle") cancels every timer with the same handler name
def regularPoll() { pollGoogle() }

def pollGoogle() {
    if (!atomicState.refreshToken || !ids()) return
    remember("lastPoll", now())
    String token = googleToken()
    if (!token) {
        if (!atomicState.authError) pollFailed("no Google access token")
        return
    }
    asynchttpGet("handlePoll", [uri: SDM_BASE, path: enterprise() + "/devices", timeout: HTTP_TIMEOUT,
                                contentType: "application/json",
                                headers: [Authorization: "Bearer ${token}".toString()]], [started: now()])
}

def handlePoll(resp, data) {
    if (resp.hasError() || resp.status != 200) {
        if (resp.status == 401) atomicState.googleTokenExpires = 0
        String why = "${resp.status}"
        try { why += " ${resp.getErrorMessage() ?: ''}" } catch (ignored) {}
        pollFailed(why)
        return
    }
    // A command went out while this was in flight, so the answer may be out of date
    if (((atomicState.lastCommand ?: 0) as long) >= (data.started as long)) {
        logDebug "Skipped an update that started before the last command"
        pollSoon(6)
        return
    }
    List devices
    try {
        devices = (resp.getJson()?.devices ?: []).findAll { isThermostat(it) }
    } catch (e) {
        pollFailed("unreadable answer: ${e.message}")
        return
    }
    int fails = (atomicState.pollFails ?: 0) as int
    if (fails) atomicState.pollFails = 0
    if (fails >= FAILS_TO_ALERT) {
        setChildStatus("ok")
        log.info "${APP_NAME}: Google can be reached again"
        problemOver("google")
    }
    remember("lastGood", now())

    List found = saveSnapshots(devices.findAll { ids().contains(lastPart(it.name)) })
    ids().each { id ->
        if (found.contains(id)) {
            publish(id as String)
            watchHouse(id as String)
        }
        else setHealth(id as String, false, "is no longer in Google's device list. Re-authorize and switch it on")
    }
}

private void pollFailed(String why) {
    int n = ((atomicState.pollFails ?: 0) as int) + 1
    if (n > FAILS_TO_ALERT) return   // already dealt with
    atomicState.pollFails = n
    // Try every minute until it's clear whether this is a real outage
    if (n < FAILS_TO_ALERT && (settings.pollMinutes ?: "1") != "1") runIn(60, "pollGoogle")
    logDebug "Couldn't get thermostat updates from Google (${n} in a row): ${why}"
    if (n == FAILS_TO_ALERT) {   // logged once per outage, not every minute
        log.warn "${APP_NAME}: no thermostat updates from Google, ${n} tries in a row failed. Last reason: ${why}"
        setChildStatus("Google unreachable")
        problem("google", [type: "google", reason: "Google can't be reached"])
    }
}

private boolean isThermostat(dev) { return dev?.name && dev.type == "sdm.devices.types.THERMOSTAT" }
private String lastPart(name) { return name.toString().tokenize("/").last() }

/* ------------------------------------------------------------------ */
/*  Thermostat state (temperatures kept in Celsius, as Google sends)   */
/* ------------------------------------------------------------------ */

Map parseThermostat(dev) {
    return [online: true, modes: [], eco: false, hasFan: false, fanOn: false] + traitChanges(dev.traits ?: [:])
}

// Only what these traits say. A full device has them all, an instant update just the ones that changed.
Map traitChanges(Map tr) {
    Map m = [:]
    def t = tr[TRAIT + "Connectivity"]
    if (t) m.online = t.status != "OFFLINE"
    t = tr[TRAIT + "Temperature"]
    if (t) m.ambientC = t.ambientTemperatureCelsius
    t = tr[TRAIT + "Humidity"]
    if (t) m.humidity = t.ambientHumidityPercent
    t = tr[TRAIT + "ThermostatMode"]
    if (t) m += [mode: t.mode] + (t.availableModes ? [modes: t.availableModes] : [:])
    t = tr[TRAIT + "ThermostatEco"]
    if (t) m += [eco: t.mode == "MANUAL_ECO", ecoHeatC: t.heatCelsius, ecoCoolC: t.coolCelsius]
    t = tr[TRAIT + "ThermostatHvac"]
    if (t) m.hvac = t.status
    t = tr[TRAIT + "ThermostatTemperatureSetpoint"]
    if (t) m += [heatC: t.heatCelsius, coolC: t.coolCelsius]
    t = tr[TRAIT + "Fan"]
    if (t) m += [hasFan: t.timerMode != null, fanOn: t.timerMode == "ON", fanEnds: t.timerMode == "ON" ? t.timerTimeout : null]
    return m
}

private List saveSnapshots(List devices) {
    Map old = atomicState.snaps ?: [:]
    Map fresh = devices.collectEntries { [(lastPart(it.name)): parseThermostat(it)] }
    // Most updates change nothing, so skip the database write. Compared as text because the
    // database can return numbers as another type and keys in another order.
    if (fresh.any { k, v -> fingerprint(v) != fingerprint(old[k]) }) atomicState.snaps = old + fresh
    return fresh.keySet() as List
}

private String fingerprint(m) { return m == null ? "" : (m as Map).sort { it.key }.toString() }

private Map snapshot(String id) { return atomicState.snaps?.get(id) as Map }

// What we expect after a successful command; the next update from Google confirms it
private void updateSnapshot(String id, Map changes) {
    Map snaps = atomicState.snaps ?: [:]
    snaps[id] = (snaps[id] ?: [:]) + changes
    atomicState.snaps = snaps
    publish(id)
}

private void setHealth(String id, boolean online, String why) {
    def d = getChildDevice(dni(id))
    if (!d) return
    d.applyEvents([[name: "healthStatus", value: online ? "online" : "offline"]])
    if (online) problemOver("offline:${id}".toString())
    else problem("offline:${id}".toString(), [type: "offline", id: id, reason: why])
}

private void publish(String id) {
    def d = getChildDevice(dni(id))
    Map t = snapshot(id)
    if (!d || !t) return
    List events = buildEvents(t)
    events.each { Map e -> if (e.name == "temperature") e.value = steadyTemp(d, e.value as BigDecimal) }
    String showing = events.collect { "${it.name}=${it.value}" }.join("|")
    if (recall("shown:${id}".toString()) != showing) {   // most updates change nothing
        d.applyEvents(events)
        remember("shown:${id}".toString(), showing)
    }
    setHealth(id, t.online as boolean, "is offline")
}

// Keeps showing the old temperature until it has moved by the chosen amount
private BigDecimal steadyTemp(d, BigDecimal temp) {
    BigDecimal step = (settings.tempStep ?: "0.1") as BigDecimal
    def shown = step > 0.1 ? d.currentValue("temperature") : null
    return shown != null && (temp - (shown as BigDecimal)).abs() < step ? shown as BigDecimal : temp
}

List buildEvents(Map t) {
    String unit = "°${location.temperatureScale}".toString()
    // In Eco the thermostat works to its Eco temperatures and Google hides the normal ones
    def heatC = t.eco ? t.ecoHeatC : t.heatC
    def coolC = t.eco ? t.ecoCoolC : t.coolC
    String op = operatingState(t)
    List ev = []
    ev << [name: "supportedThermostatModes", value: JsonOutput.toJson(t.modes.collect { hubMode(it) })]
    ev << [name: "supportedThermostatFanModes", value: JsonOutput.toJson(t.hasFan ? ["auto", "on"] : ["auto"])]
    ev << [name: "temperature", value: toHub(t.ambientC, 1), unit: unit]
    ev << [name: "humidity", value: t.humidity == null ? null : (t.humidity as BigDecimal).setScale(0, BigDecimal.ROUND_HALF_UP), unit: "%"]
    ev << [name: "thermostatMode", value: hubMode(t.mode)]
    ev << [name: "ecoMode", value: t.eco ? "on" : "off"]
    ev << [name: "ecoHeatingSetpoint", value: setpointToHub(t.ecoHeatC), unit: unit]
    ev << [name: "ecoCoolingSetpoint", value: setpointToHub(t.ecoCoolC), unit: unit]
    if (t.mode in ["HEAT", "HEATCOOL"]) ev << [name: "heatingSetpoint", value: setpointToHub(heatC), unit: unit]
    if (t.mode in ["COOL", "HEATCOOL"]) ev << [name: "coolingSetpoint", value: setpointToHub(coolC), unit: unit]
    ev << [name: "thermostatSetpoint", value: setpointToHub(activeSetpoint(t, heatC, coolC, op)), unit: unit]
    ev << [name: "thermostatOperatingState", value: op]
    ev << [name: "thermostatFanMode", value: t.fanOn ? "on" : "auto"]
    ev << [name: "fanTimerEnds", value: t.fanEnds ?: (t.fanOn ? "running" : "not running")]
    return ev.findAll { it.value != null }
}

private def activeSetpoint(Map t, heatC, coolC, String op) {
    if (t.mode == "HEAT") return heatC
    if (t.mode == "COOL") return coolC
    if (t.mode != "HEATCOOL") return null
    if (heatC == null || coolC == null) return heatC ?: coolC
    if (op == "heating") return heatC
    if (op == "cooling" || t.ambientC == null) return coolC
    BigDecimal a = t.ambientC as BigDecimal
    return (a - (heatC as BigDecimal)).abs() <= ((coolC as BigDecimal) - a).abs() ? heatC : coolC
}

private String operatingState(Map t) {
    if (t.hvac == "HEATING") return "heating"
    if (t.hvac == "COOLING") return "cooling"
    return t.fanOn ? "fan only" : "idle"
}

private String hubMode(m) { return m == null ? null : (m == "HEATCOOL" ? "auto" : m.toString().toLowerCase()) }

private boolean usesF() { return location.temperatureScale == "F" }

BigDecimal toHub(c, int decimals) {
    if (c == null) return null
    BigDecimal v = c as BigDecimal
    if (usesF()) v = v * 1.8 + 32
    return v.setScale(decimals, BigDecimal.ROUND_HALF_UP)
}

// Nest works in whole degrees F or half degrees C
BigDecimal setpointToHub(c) {
    if (c == null) return null
    if (usesF()) return toHub(c, 0)
    return ((c as BigDecimal) * 2).setScale(0, BigDecimal.ROUND_HALF_UP) / 2
}

BigDecimal toCelsius(temp) {
    BigDecimal v = temp as BigDecimal
    if (usesF()) v = (v - 32) / 1.8
    return v.setScale(4, BigDecimal.ROUND_HALF_UP)
}

// Smallest gap Nest allows between heat and cool: 1.5 C / 3 F
private BigDecimal minGap() { return usesF() ? 1.6666 : 1.5 }

/* ------------------------------------------------------------------ */
/*  Watching the house: low temperature, heat not working, limits      */
/* ------------------------------------------------------------------ */

// Runs on real readings from Google only, never on what we expect after a command
private void watchHouse(String id) {
    Map t = snapshot(id)
    if (!t) return
    if (t.online && t.ambientC != null) watchCold(id, t)
    watchHeat(id, t)
    if (t.online) enforceLimits(id, t)
}

private void watchCold(String id, Map t) {
    String key = "cold:${id}".toString()
    BigDecimal limit = settings.coldEnabled && settings.lowTemp != null ? settings.lowTemp as BigDecimal : null
    BigDecimal temp = toHub(t.ambientC, 1)
    if (limit == null || temp >= limit + 1) problemOver(key)   // a full degree, so it doesn't go back and forth
    else if (temp < limit) problem(key, [type: "cold", id: id, reason: "is below ${limit.stripTrailingZeros().toPlainString()} ${location.temperatureScale}".toString()])
}

// at: when the house last got warmer (or heating began), lowC: the lowest temperature since
private void watchHeat(String id, Map t) {
    String key = "noheat:${id}".toString()
    Map all = atomicState.heatWatch ?: [:]
    Map w = all[id]
    if (!settings.noHeatEnabled || t.hvac != "HEATING" || !t.online || t.ambientC == null) {
        if (w) { all.remove(id); atomicState.heatWatch = all }
        if (!settings.noHeatEnabled || (t.online && t.hvac != "HEATING")) problemOver(key)
        return
    }
    BigDecimal temp = t.ambientC as BigDecimal
    if (!w || temp >= (w.lowC as BigDecimal) + 0.5) {
        all[id] = [at: now(), lowC: temp]
        atomicState.heatWatch = all
        if (w) problemOver(key)
        return
    }
    if (temp < (w.lowC as BigDecimal)) {
        all[id] = [at: w.at, lowC: temp]
        atomicState.heatWatch = all
    }
    int minutes = (settings.noHeatMinutes ?: 90) as int
    def target = t.eco ? t.ecoHeatC : t.heatC
    if (target != null && temp <= (target as BigDecimal) - 1.0 && now() - (w.at as long) >= minutes * 60000L) {
        problem(key, [type: "noheat", id: id, reason: "has been heating for ${minutes} minutes without getting warmer".toString()])
    }
}

private BigDecimal limitC(String name) { return settings[name] == null ? null : toCelsius(settings[name]) }

private String limitsProblem() {
    BigDecimal hMin = limitC("heatMin"), hMax = limitC("heatMax"), cMin = limitC("coolMin"), cMax = limitC("coolMax")
    if ([hMin, hMax, cMin, cMax].any { it != null && (it < MIN_C || it > MAX_C) }) return "Nest accepts ${usesF() ? '50 to 90°F' : '9 to 32°C'}"
    if (hMin != null && hMax != null && hMin > hMax) return "the lowest heat setting is above the highest"
    if (cMin != null && cMax != null && cMin > cMax) return "the lowest cool setting is above the highest"
    if (hMin != null && cMax != null && cMax - hMin < minGap() - 0.001) return "the highest cool setting must be at least ${usesF() ? '3°F' : '1.5°C'} above the lowest heat setting"
    return null
}

// which: "heat" or "cool"
private BigDecimal withinLimits(String which, BigDecimal tempC) {
    if (!settings.limitsEnabled || tempC == null || limitsProblem()) return tempC
    BigDecimal low = limitC(which + "Min"), high = limitC(which + "Max")
    if (low != null && tempC < low) return low
    if (high != null && tempC > high) return high
    return tempC
}

private void enforceLimits(String id, Map t) {
    if (!settings.limitsEnabled || t.eco) return
    Map want = [:]
    if (t.mode in ["HEAT", "HEATCOOL"]) want.heat = limitFix("heat", t.heatC)
    if (t.mode in ["COOL", "HEATCOOL"]) want.cool = limitFix("cool", t.coolC)
    want = want.findAll { k, v -> v != null }
    if (!want) return
    // Spaced out, so a tug-of-war can't use up Google's command allowance
    if (now() - ((recall("limited:${id}".toString()) ?: 0) as long) < 180000L) return
    remember("limited:${id}".toString(), now())
    log.info "${nameOf(id)}: set temperature is outside the limits, putting it back to ${want.collect { k, v -> "${k} ${setpointToHub(v)}°" }.join(', ')}"
    startAction(id, "temps", want + [auto: true])
}

private BigDecimal limitFix(String which, tempC) {
    if (tempC == null) return null
    BigDecimal is = tempC as BigDecimal, ok = withinLimits(which, is)
    return (ok - is).abs() > 0.05 ? ok : null
}

/* ------------------------------------------------------------------ */
/*  Instant updates (Google Pub/Sub push)                              */
/* ------------------------------------------------------------------ */

private String pushUrl() { return "${getFullApiServerUrl()}/nestEvent?access_token=${state.accessToken}&key=${state.pushKey}" }

// Always answers 200: anything else makes Google send the same message again and again
def handleEvent() {
    try {
        if (settings.pushEnabled && pushKeyOk(params.key)) applyEvent(request?.JSON)
    } catch (e) {
        logDebug "Couldn't use an instant update: ${e.message}"
    }
    return render(contentType: "application/json", status: 200, data: "{}")
}

private boolean pushKeyOk(key) {
    if (!state.pushKey || (state.pushKeyOptional && !key) || key?.toString() == state.pushKey) return true
    logDebug "Ignored an instant update with a missing or wrong key"
    return false
}

private void applyEvent(body) {
    String packed = body?.message?.data
    if (!packed || packed.length() > 100000) return
    def event = new JsonSlurper().parseText(new String(packed.decodeBase64(), "UTF-8"))
    def update = event?.resourceUpdate
    String name = update?.name ?: ""
    if (!name.startsWith("enterprises/${settings.projectId.trim()}/devices/".toString())) return
    String id = lastPart(name)
    if (!ids().contains(id) || !update.traits) return   // another thermostat, or a camera
    Long at = eventTime(event.timestamp)
    // Too old, or from before our own last command: the regular update covers it
    if (at == null || now() - at > 600000L || at < ((atomicState.lastCommand ?: 0) as long)) return
    remember("lastEvent", now())
    if (!snapshot(id)) { pollSoon(1); return }
    // Google doesn't promise to send them in order
    Map traits = update.traits.findAll { k, v ->
        String seen = "event:${id}:${k}".toString()
        if (at < ((recall(seen) ?: 0) as long)) return false
        remember(seen, at)
        return true
    }
    Map changes = traitChanges(traits)
    if (!changes) return
    logDebug "${nameOf(id)}: instant update ${changes}"
    updateSnapshot(id, changes)
    watchHouse(id)
    if (changes.containsKey("mode") || changes.containsKey("eco")) pollSoon(3)   // the other settings change with these
}

// "2027-01-01T20:34:56.123456Z" to milliseconds
Long eventTime(t) {
    String text = t?.toString()
    if (!text || text.length() < 20) return null
    long ms = Date.parse("yyyy-MM-dd'T'HH:mm:ssZ", text.substring(0, 19) + "+0000").time
    String part = text.charAt(19) == '.' as char ? text.substring(20).replaceAll(/[^0-9].*/, "") : ""
    return ms + (part ? (part + "00").substring(0, 3) as int : 0)
}

/* ------------------------------------------------------------------ */
/*  Commands from the devices                                          */
/* ------------------------------------------------------------------ */

def childSetMode(String dni, String mode) {
    String want = mode?.toLowerCase() == "auto" ? "HEATCOOL" : mode?.toUpperCase()
    startAction(idOf(dni), "mode", [mode: want])
}

def childSetEco(String dni, boolean on) { startAction(idOf(dni), "mode", [eco: on]) }

def childSetFan(String dni, int minutes) { startAction(idOf(dni), "fan", [minutes: minutes]) }

def childSetpoints(String dni, heatTemp, coolTemp) {
    String id = idOf(dni)
    Map temps = [heat: heatTemp, cool: coolTemp].findAll { k, v -> v != null }.collectEntries { k, v -> [(k): toCelsius(v)] }
    if (temps.any { k, v -> v < MIN_C || v > MAX_C }) {
        log.warn "${nameOf(id)}: temperature change ignored. Nest accepts ${usesF() ? '50 to 90°F' : '9 to 32°C'}."
        return
    }
    temps.each { k, v ->
        BigDecimal ok = withinLimits(k as String, v as BigDecimal)
        if (ok != v) log.info "${nameOf(id)}: ${k} setting changed to ${setpointToHub(ok)}° to stay within the limits"
        pendingTemps.put(pendingKey(id, k as String), ok)
    }
    runInMillis(1200, "sendPendingTemps")
}

private String pendingKey(String id, String which) { return "${app.id}:${id}:${which}".toString() }

def sendPendingTemps() {
    (settings.selected ?: []).each { id ->
        BigDecimal h = pendingTemps.remove(pendingKey(id as String, "heat"))
        BigDecimal c = pendingTemps.remove(pendingKey(id as String, "cool"))
        if (h != null || c != null) startAction(id as String, "temps", [heat: h, cool: c])
    }
}

// kind: "mode" (mode and Eco), "temps" or "fan". A newer action of the same kind cancels older retries.
private void startAction(String id, String kind, Map want) {
    Map latest = atomicState.latest ?: [:]
    String key = "${id}:${kind}".toString()
    long seq = Math.max(now(), ((latest[key] ?: 0) as long) + 1)
    latest[key] = seq
    atomicState.latest = latest
    runAction([id: id, kind: kind, want: want, seq: seq, attempt: 1])
}

def runAction(Map a) {
    String id = a.id
    if (!ids().contains(id)) return   // removed from this hub since
    if ((atomicState.latest?.get("${id}:${a.kind}".toString()) ?: 0) as long != a.seq as long) return   // replaced
    String result
    if (!snapshot(id)) result = fetchOne(id) ? "ok" : "retry"
    if (result != "retry") {
        if (a.kind == "mode") result = doMode(id, a.want as Map)
        else if (a.kind == "fan") result = doFan(id, a.want.minutes as int)
        else result = doTemps(id, a.want as Map)
    }
    boolean again = result == "retry" && (a.attempt as int) < MAX_ATTEMPTS
    if (a.kind == "mode" && (again || atomicState.modeRetry?.get(id))) {
        Map waiting = atomicState.modeRetry ?: [:]
        if (again) waiting[id] = now() else waiting.remove(id)
        atomicState.modeRetry = waiting
    }
    String key = "command:${id}:${a.kind}".toString()
    if (result == "ok" && atomicState.problems?.get(key)) saveProblem(key, null)   // an earlier failure no longer matters
    if (result == "retry" || result == "refused") {
        if (again) {
            logDebug "${nameOf(id)}: Google didn't take the ${a.kind} change, trying again in ${RETRY_SECONDS} seconds"
            runIn(RETRY_SECONDS, "runAction", [data: a + [attempt: (a.attempt as int) + 1], overwrite: false])
        } else if (!a.want.auto) {
            problem(key, [type: "command", id: id, reason: a.kind == "temps" ? "temperature" : a.kind])
        }
    }
    pollSoon(6)
}

private String doMode(String id, Map want) {
    Map t = snapshot(id)
    if (want.eco != null) {
        String r = sendCommand(id, "ThermostatEco.SetMode", [mode: want.eco ? "MANUAL_ECO" : "OFF"])
        if (r == "ok") updateSnapshot(id, [eco: want.eco, stale: true])
        return r
    }
    if (!(want.mode in t.modes)) {
        log.warn "${nameOf(id)}: mode '${hubMode(want.mode)}' isn't available. Options: ${t.modes.collect { hubMode(it) }.join(', ')}"
        return "fail"
    }
    if (t.eco) {   // asking for a mode ends Eco
        String r = sendCommand(id, "ThermostatEco.SetMode", [mode: "OFF"])
        if (r != "ok") return r
        updateSnapshot(id, [eco: false, stale: true])
    }
    String r = sendCommand(id, "ThermostatMode.SetMode", [mode: want.mode])
    if (r == "ok") updateSnapshot(id, [mode: want.mode, stale: true])
    return r
}

private String doFan(String id, int minutes) {
    if (!snapshot(id).hasFan) {
        log.warn "${nameOf(id)}: Google reports no fan control for this thermostat"
        return "fail"
    }
    Map p = minutes > 0 ? [timerMode: "ON", duration: "${minutes * 60}s".toString()] : [timerMode: "OFF"]
    String r = sendCommand(id, "Fan.SetTimer", p)
    if (r == "ok") updateSnapshot(id, [fanOn: minutes > 0, fanEnds: null])
    return r
}

private String doTemps(String id, Map want) {
    // The mode change that belongs with this temperature hasn't got through yet, so wait for it
    if (now() - ((atomicState.modeRetry?.get(id) ?: 0) as long) < (RETRY_SECONDS + 30) * 1000L) return "retry"
    Map t = snapshot(id)
    if (t.eco) {
        if (!settings.exitEco) {
            log.warn "${nameOf(id)}: temperature change ignored because Eco is on"
            return "fail"
        }
        String r = sendCommand(id, "ThermostatEco.SetMode", [mode: "OFF"])
        if (r != "ok") return r
        updateSnapshot(id, [eco: false, stale: true])
        t = snapshot(id)
    }
    // After a mode or Eco change we don't know the thermostat's other setpoint yet
    if (t.mode == "HEATCOOL" && t.stale && (want.heat == null || want.cool == null)) {
        if (!fetchOne(id)) return "retry"
        t = snapshot(id)
    }
    BigDecimal h = want.heat as BigDecimal
    BigDecimal c = want.cool as BigDecimal
    String r
    if (t.mode == "HEAT" && h != null) {
        r = sendCommand(id, "ThermostatTemperatureSetpoint.SetHeat", [heatCelsius: h])
        if (r == "ok") updateSnapshot(id, [heatC: h])
    } else if (t.mode == "COOL" && c != null) {
        r = sendCommand(id, "ThermostatTemperatureSetpoint.SetCool", [coolCelsius: c])
        if (r == "ok") updateSnapshot(id, [coolC: c])
    } else if (t.mode == "HEATCOOL") {
        Map range = resolveRange(h, c, t.heatC as BigDecimal, t.coolC as BigDecimal)
        if (!range) {
            if (!want.auto) log.warn "${nameOf(id)}: temperature change ignored. Cool must be at least ${usesF() ? '3°F' : '1.5°C'} above heat, within Nest's range."
            return "fail"
        }
        r = sendCommand(id, "ThermostatTemperatureSetpoint.SetRange", [heatCelsius: range.heat, coolCelsius: range.cool])
        if (r == "ok") updateSnapshot(id, [heatC: range.heat, coolC: range.cool])
    } else {
        log.warn "${nameOf(id)}: ${h != null ? 'heating' : 'cooling'} setpoint ignored because the thermostat is in ${hubMode(t.mode)} mode"
        return "fail"
    }
    return r
}

// Changing one side moves the other only if they'd be too close. Returns null if it can't work.
Map resolveRange(BigDecimal h, BigDecimal c, BigDecimal nowHeat, BigDecimal nowCool) {
    BigDecimal gap = minGap()
    BigDecimal slack = 0.001
    if (h != null && c != null) {
        if (c - h < gap - slack) return null
    } else if (h != null) {
        if (nowCool == null) return null
        c = nowCool - h < gap - slack ? h + gap : nowCool
    } else {
        if (nowHeat == null) return null
        h = c - nowHeat < gap - slack ? c - gap : nowHeat
    }
    if (h < MIN_C || c > MAX_C) return null
    return [heat: h, cool: c]
}

// One thermostat, right now
private boolean fetchOne(String id) {
    try {
        def dev = sdmGet("/devices/${id}")
        if (!dev?.traits) return false
        Map snaps = atomicState.snaps ?: [:]
        snaps[id] = parseThermostat(dev)
        atomicState.snaps = snaps
        return true
    } catch (e) {
        log.warn "${nameOf(id)}: couldn't read the thermostat: ${errText(e)}"
        return false
    }
}

// Returns "ok", "retry" (rate limit, network, Google trouble), "refused" (Google said no)
// or "fail" (signed out, which has its own alert)
private String sendCommand(String id, String command, Map params, boolean retried = false) {
    String token = googleToken()
    if (!token) {
        log.warn "${nameOf(id)}: can't send ${command}: ${atomicState.authError ?: 'no Google access token'}"
        return atomicState.authError ? "fail" : "retry"
    }
    try {
        httpPost([uri: SDM_BASE, path: "${enterprise()}/devices/${id}:executeCommand".toString(),
                  timeout: COMMAND_TIMEOUT, requestContentType: "application/json", contentType: "application/json",
                  headers: [Authorization: "Bearer ${token}".toString()],
                  body: JsonOutput.toJson([command: COMMAND + command, params: params])]) { }
        atomicState.lastCommand = now()
        logDebug "${nameOf(id)}: sent ${command} ${params}"
        return "ok"
    } catch (e) {
        int code = httpStatus(e)
        if (code == 401 && !retried) {
            atomicState.googleTokenExpires = 0
            return sendCommand(id, command, params, true)
        }
        log.warn "${nameOf(id)}: ${command} failed: ${errText(e)}"
        return (code == 0 || code == 408 || code == 429 || code >= 500) ? "retry" : "refused"
    }
}

/* ------------------------------------------------------------------ */
/*  Alerts                                                             */
/*                                                                     */
/*  Each problem is kept until it's over and its texts are sent:       */
/*    type, id, reason, since, sent (texts so far), lastSent, over     */
/* ------------------------------------------------------------------ */

private void problem(String key, Map info) {
    Map all = atomicState.problems ?: [:]
    Map p = all[key]
    if (p && !p.over) return   // already known
    log.warn "${APP_NAME}: ${info.id ? nameOf(info.id) + ' ' : ''}${info.type == 'command' ? info.reason + ' change could not be sent' : info.reason}"
    // Back again before the "it's over" text went out: carry on with the same problem
    all[key] = p ? p + [over: false] : [since: now(), sent: 0, lastSent: 0, over: false] + info
    atomicState.problems = all
    runIn(1, "checkProblems")
}

private void problemOver(String key) {
    Map all = atomicState.problems ?: [:]
    Map p = all[key]
    if (!p || p.over) return
    if (p.id) log.info "${nameOf(p.id)} ${[offline: 'is back online', cold: 'has warmed back up', noheat: 'heat problem is over'][p.type] ?: 'is fine again'}"
    all[key] = p + [over: true]
    atomicState.problems = all
    runIn(1, "checkProblems")
}

private boolean wantsText(String type) {
    if (type in ["cold", "coldover"]) return settings.coldEnabled == true
    if (type in ["noheat", "heatover"]) return settings.noHeatEnabled == true
    return settings.textTypes == null || (settings.textTypes as List).contains(type)
}

// Sends whatever is due, then schedules itself for the next thing
def checkProblems() {
    List keys = ((atomicState.problems ?: [:]).keySet() as List)
    if (!keys) return
    List setup = settings.twilioEnabled ? twilioProblems() : []
    if (setup) log.warn "${APP_NAME}: texts can't be sent: ${setup.join('; ')}"
    boolean ready = settings.twilioEnabled && !setup
    List waits = []
    keys.each { String key ->
        Map p = atomicState.problems[key]
        if (!p) return
        String type = p.over ? OVER_TEXT[p.type] : p.type
        // Over: only worth a text if we texted about the problem in the first place
        if (p.over && (!ready || !p.sent || !wantsText(type))) { saveProblem(key, null); return }
        if (!ready || !wantsText(type)) {
            if (p.type == "command") saveProblem(key, null)
            return
        }
        Long due = p.over ? 0L : dueAt(p)
        if (due == null) return
        if (due > now()) { waits << due - now(); return }
        long blocked = HOUSE_TEXTS.containsKey(type) && settings.quietUrgent != false ? 0L : blockedFor()
        if (blocked > 0) {
            logDebug "Text held back for ${(blocked / 60000L) as int} min (quiet hours or maximum reached): ${type}"
            waits << blocked
            return
        }
        Map q = p + [sent: (p.sent as int) + 1, lastSent: now()]
        atomicState.smsTimes = recentTexts() + [now()]
        sendText(buildText(type, q))
        if (p.over || p.type == "command") { saveProblem(key, null); return }
        saveProblem(key, q)
        Long next = dueAt(q)
        if (next != null) waits << next - now()
    }
    if (waits) runIn((Math.max(1000L, waits.min() as long) / 1000L) as int, "checkProblems")
}

// When the next text about this problem is due, or null if there won't be one
private Long dueAt(Map p) {
    if (!(p.sent as int)) {
        return p.type == "command" || HOUSE_TEXTS.containsKey(p.type) ? 0L : (p.since as long) + ((settings.waitMinutes == null ? 5 : settings.waitMinutes) as long) * 60000L
    }
    long every = (settings.remindMinutes ?: "0") as long
    int max = (settings.maxReminders == null ? 3 : settings.maxReminders) as int
    if (every == 0L || (max > 0 && (p.sent as int) > max)) return null
    return (p.lastSent as long) + every * 60000L
}

private void saveProblem(String key, Map p) {
    Map all = atomicState.problems ?: [:]
    if (p == null) all.remove(key) else all[key] = p
    atomicState.problems = all
}

private long periodMs() { return settings.maxPeriod == "day" ? 86400000L : 3600000L }
private List recentTexts() { return (atomicState.smsTimes ?: []).findAll { (it as long) > now() - periodMs() } }

// Milliseconds until a text may go out: quiet hours, or the maximum per hour/day
private long blockedFor() {
    int quiet = quietMinutesLeft(new Date().format("HH:mm", location.timeZone))
    if (quiet > 0) return quiet * 60000L
    int max = (settings.maxTexts ?: 10) as int
    List sent = recentTexts()
    if (sent.size() < max) return 0L
    return (sent[sent.size() - max] as long) + periodMs() - now() + 1000L
}

int quietMinutesLeft(String clock) {
    if (!settings.quietFrom || !settings.quietTo) return 0
    int from = minuteOfDay(settings.quietFrom), to = minuteOfDay(settings.quietTo), at = minuteOfDay(clock)
    boolean quiet = from <= to ? (at >= from && at < to) : (at >= from || at < to)
    return quiet ? (to - at + 1440) % 1440 : 0
}

// Takes "22:30" or the hub's "2026-12-28T22:30:00.000-0500"
private int minuteOfDay(t) {
    String s = t.toString()
    if (s.contains("T")) s = s.substring(s.indexOf("T") + 1)
    return (s.substring(0, 2) as int) * 60 + (s.substring(3, 5) as int)
}

private String buildText(String type, Map p) {
    String text = settings["text_${type}".toString()]?.trim() ?: TEXT_DEFAULTS[type]
    Map t = (p.id ? snapshot(p.id) : null) ?: [:]
    String unit = " ${location.temperatureScale}"   // no degree sign: it makes texts cost more
    String target = "unknown"
    if (t) {
        def h = setpointToHub(t.eco ? t.ecoHeatC : t.heatC), c = setpointToHub(t.eco ? t.ecoCoolC : t.coolC)
        if (t.mode == "HEAT" && h != null) target = "${h}${unit}"
        else if (t.mode == "COOL" && c != null) target = "${c}${unit}"
        else if (t.mode == "HEATCOOL" && h != null && c != null) target = "${h}-${c}${unit}"
        else if (t.mode == "OFF") target = "off"
    }
    Date d = new Date()
    Map values = [hub       : location.name,
                  thermostat: p.id ? nameOf(p.id) : "Nest thermostats",
                  reason    : p.reason,
                  temp      : t.ambientC != null ? "${toHub(t.ambientC, 1)}${unit}" : "unknown",
                  humidity  : t.humidity != null ? "${(t.humidity as BigDecimal).setScale(0, BigDecimal.ROUND_HALF_UP)}%" : "unknown",
                  mode      : t.mode ? hubMode(t.mode) + (t.eco ? " (Eco)" : "") : "unknown",
                  setpoint  : target,
                  duration  : durationText(now() - (p.since as long)),
                  count     : p.sent,
                  time      : d.format("h:mm a", location.timeZone),
                  date      : d.format("MMM d", location.timeZone)]
    values.each { k, v -> text = text.replace("%${k}%".toString(), v == null ? "" : v.toString()) }
    return text
}

private String durationText(long ms) {
    int m = (ms / 60000L) as int
    if (m < 60) return "${m} min"
    if (m < 1440) return "${m.intdiv(60)} hr ${m % 60} min"
    return "${m.intdiv(1440)} day${m.intdiv(1440) == 1 ? '' : 's'} ${m.intdiv(60) % 24} hr"
}

private Map sampleProblem(String type) {
    return [type: type, id: !(type in ["signin", "google", "recovered"]) ? (ids() ? ids()[0] : null) : null, sent: 1, since: now() - 600000L,
            reason: type == "command" ? "temperature" : ([offline: "is offline", cold: "is below the limit",
                    noheat: "has been heating for ${settings.noHeatMinutes ?: 90} minutes without getting warmer"][type] ?: TEXT_TYPES[type])]
}

/* ------------------------------------------------------------------ */
/*  Text messages (Twilio)                                             */
/* ------------------------------------------------------------------ */

private List recipients() { return (settings.twilioTo ?: "").split(",").collect { it.replaceAll(/[\s().-]/, "") }.findAll { it }.unique() }

private List twilioProblems() {
    List p = []
    String sid = settings.twilioSid?.trim() ?: ""
    String key = settings.twilioKeySid?.trim() ?: ""
    String from = settings.twilioFrom?.trim() ?: ""
    if (!sid.startsWith("AC")) p << "Account SID should start with AC"
    if (key && !key.startsWith("SK")) p << "API Key SID should start with SK"
    if (!settings.twilioToken) p << "API Key Secret or Auth Token is missing"
    if (!(from ==~ /\+\d{8,15}/ || from.startsWith("MG"))) p << "From should look like +16175551234, or start with MG"
    if (!recipients()) p << "add at least one number to text"
    recipients().findAll { !(it ==~ /\+\d{8,15}/) }.each { p << "the number ${mask(it)} should look like +16175551234".toString() }
    return p
}

private void sendText(String msg) {
    String text = msg.length() > 1500 ? msg.substring(0, 1497) + "..." : msg
    recipients().each { postText([to: it, msg: text, tries: 0]) }
}

private Map twilioRequest(String path) {
    String sid = settings.twilioSid.trim()
    String user = settings.twilioKeySid?.trim() ?: sid
    String auth = "${user}:${settings.twilioToken.trim()}".toString().bytes.encodeBase64().toString()
    return [uri: "https://api.twilio.com/2010-04-01/Accounts/${sid}/${path}".toString(),
            headers: [Authorization: "Basic ${auth}".toString()], contentType: "application/json", timeout: HTTP_TIMEOUT]
}

// job: to, msg, tries (retries used so far)
private void postText(Map job) {
    String from = settings.twilioFrom.trim()
    Map req = twilioRequest("Messages.json")
    req.requestContentType = "application/x-www-form-urlencoded"
    req.body = "To=${enc(job.to)}&${from.startsWith('MG') ? 'MessagingServiceSid' : 'From'}=${enc(from)}&Body=${enc(job.msg)}".toString()
    asynchttpPost("twilioResponse", req, job)
}

def retryText(Map job) {
    if (settings.twilioEnabled && !twilioProblems() && recipients().contains(job.to)) postText(job)
}

def twilioResponse(resp, data) {
    int code = (resp.status ?: 0) as int
    if (code == 200 || code == 201) {
        textResult(data.to, "accepted by Twilio, checking delivery")
        String sid = null
        try { sid = resp.getJson()?.sid } catch (ignored) {}
        if (sid) runIn(20, "checkText", [data: [to: data.to, msg: data.msg, sid: sid, checks: 1], overwrite: false])
        return
    }
    String why = "HTTP ${code}"
    try {
        def body = new JsonSlurper().parseText(resp.getErrorData())
        if (body?.message) why = "${body.message} (Twilio error ${body.code})"
    } catch (ignored) {}
    why = maskNumbers(why)
    int tries = (data.tries ?: 0) as int
    // 408 is also what a hub without internet gets
    if ((code == 0 || code == 408 || code == 429 || code >= 500) && tries < SMS_RETRY.size()) {
        log.warn "${APP_NAME}: text to ${mask(data.to)} failed, will retry: ${why}"
        textResult(data.to, "failed, retrying: ${why}")
        runIn(SMS_RETRY[tries] as int, "retryText", [data: [to: data.to, msg: data.msg, tries: tries + 1], overwrite: false])
    } else {
        textFailed(data, why)
    }
}

// Accepted isn't delivered: a carrier can still block the text, so ask Twilio what happened
def checkText(Map job) {
    if (settings.twilioEnabled && !twilioProblems()) asynchttpGet("textStatus", twilioRequest("Messages/${job.sid}.json"), job)
}

def textStatus(resp, data) {
    Map m = [:]
    if (resp.status == 200) try { m = (resp.getJson() ?: [:]) as Map } catch (ignored) {}
    if (m.status == "delivered") {
        textResult(data.to, "delivered")
    } else if (m.status in ["failed", "undelivered"]) {
        String hint = m.error_code?.toString() == "30034" ? ": this Twilio number isn't registered for US texting (A2P 10DLC)" : ""
        textFailed(data, "${m.status}, Twilio error ${m.error_code ?: 'unknown'}${hint}")
    } else if ((data.checks as int) < 3) {
        runIn(60, "checkText", [data: [to: data.to, msg: data.msg, sid: data.sid, checks: (data.checks as int) + 1], overwrite: false])
    } else {
        textResult(data.to, "accepted by Twilio, delivery not confirmed")
    }
}

private void textFailed(data, String why) {
    textResult(data.to, "FAILED: ${why}")
    log.error "${APP_NAME}: text to ${mask(data.to)} failed: ${why}"
}

private void textResult(String to, String result) {
    Map r = atomicState.smsResults ?: [:]
    r[to] = "${result} (${new Date().format('MMM d h:mm a', location.timeZone)})".toString()
    atomicState.smsResults = r
}

private String mask(to) { return "***" + (to.toString().length() > 4 ? to.toString()[-4..-1] : "") }
private String maskNumbers(String s) { return s.replaceAll(/\+\d{4,11}(\d{4})/, '***$1') }

/* ------------------------------------------------------------------ */
/*  Helpers                                                            */
/* ------------------------------------------------------------------ */

private def htmlPage(int status, String title, String msg) {
    return render(contentType: "text/html", status: status, data:
        "<!DOCTYPE html><html><head><meta name='viewport' content='width=device-width,initial-scale=1'>" +
        "<meta name='referrer' content='no-referrer'><title>${esc(title)}</title></head>" +
        "<body style='font-family:sans-serif;padding:24px'><h2>${esc(title)}</h2><p>${esc(msg)}</p></body></html>")
}

private int httpStatus(e) {
    try { return (e.response?.status ?: 0) as int } catch (ignored) { return 0 }
}

private String errText(e) {
    try {
        def d = e.response?.data
        def m = d?.error_description ?: (d?.error instanceof Map ? d.error.message : d?.error)
        if (m) return "${e.response.status}: ${m}"
    } catch (ignored) {}
    return e.message ?: e.toString()
}

private void logDebug(msg) { if (settings.logEnable) log.debug msg }

// Names from Google are used in device labels and lists, where HTML has no business
private String plain(s) { return s == null ? null : s.toString().replaceAll(/[<>"&]/, "").trim() }

private String esc(s) {
    if (s == null) return ""
    return s.toString().replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            .replace("\"", "&quot;").replace("'", "&#39;")
}
