/**
 *  Nest Thermostat Connect - Thermostat (child device)
 *  https://github.com/rdrivas43/Hubitat-Nest-Thermostat-Connect
 *  License: GPL-3.0
 *
 *  Version: 1.2.1
 *  Changelog:
 *    1.2.1 (2027-01-01) - Each logged item has its own switch, because the device page only allowed one
 *                         pick from the list.
 *    1.2.0 (2027-01-01) - Choose which items are logged, and how often.
 *    1.1.0 (2027-01-01) - Quieter logs: by default only mode, Eco, setpoint and fan changes are logged.
 *                         The new "Logging" preference replaces "Log changes".
 *    1.0.1 (2026-12-28) - Compares numbers as numbers, so 68 and 68.0 don't count as a change. Clear
 *                         warnings for missing values or a missing app instead of errors.
 *    1.0.0 (2026-12-28) - Initial release.
 *
 *  Created by the "Nest Thermostat Connect" app, one per selected thermostat.
 *  Don't add this device by hand; the app does all the talking to Google.
 */
import groovy.transform.Field

@Field static final String DRIVER_VERSION = "1.2.1"
@Field static final List MAIN_CHANGES = ["thermostatMode", "ecoMode", "heatingSetpoint", "coolingSetpoint", "thermostatFanMode"]   // logged unless chosen otherwise
@Field static final Map LOG_ITEMS = [
    temperature: "Temperature", humidity: "Humidity", thermostatMode: "Mode", ecoMode: "Eco on/off",
    heatingSetpoint: "Heating setpoint", coolingSetpoint: "Cooling setpoint", thermostatSetpoint: "Active setpoint",
    ecoHeatingSetpoint: "Eco heating setpoint", ecoCoolingSetpoint: "Eco cooling setpoint",
    thermostatOperatingState: "Heating / cooling / idle", thermostatFanMode: "Fan", fanTimerEnds: "Fan timer end",
    healthStatus: "Online / offline", status: "Google connection"]

metadata {
    definition(name: "Nest Thermostat Connect Device", namespace: "rdrcode", author: "RDR",
               importUrl: "https://raw.githubusercontent.com/rdrivas43/Hubitat-Nest-Thermostat-Connect/main/NestThermostat-Driver.groovy") {
        capability "Actuator"
        capability "Sensor"
        capability "Thermostat"
        capability "TemperatureMeasurement"
        capability "RelativeHumidityMeasurement"
        capability "Refresh"

        attribute "ecoMode", "enum", ["on", "off"]
        attribute "ecoHeatingSetpoint", "number"
        attribute "ecoCoolingSetpoint", "number"
        attribute "fanTimerEnds", "string"
        attribute "healthStatus", "enum", ["online", "offline"]
        // Values must match the app's setChildStatus() calls exactly
        attribute "status", "enum", ["ok", "re-authorization needed", "not connected", "Google unreachable"]

        command "ecoOn"
        command "ecoOff"
        command "setHeatCoolSetpoints", [[name: "Heat to*", type: "NUMBER"], [name: "Cool to*", type: "NUMBER"]]
        command "runFan", [[name: "Minutes*", type: "NUMBER", description: "1 to 720"]]
    }

    preferences {
        input "fanMinutes", "number", title: "Fan run time (minutes)",
              description: "How long the fan runs when it is turned on", defaultValue: 15, range: "1..720"
        input "logChanges", "bool", title: "Log changes",
              description: "Warnings are always logged. Every change still shows under Events.", defaultValue: true
        input "logEvery", "enum", title: "How often to log", defaultValue: "0",
              options: ["0": "Right away, every change", "5": "At most every 5 minutes", "15": "At most every 15 minutes",
                        "30": "At most every 30 minutes", "60": "At most every hour", "180": "At most every 3 hours",
                        "360": "At most every 6 hours", "720": "At most every 12 hours", "1440": "At most once a day"]
        // One switch each: the device page doesn't handle picking several items from a list
        LOG_ITEMS.each { name, title ->
            input "log_${name}".toString(), "bool", title: "Log: ${title}".toString(), defaultValue: MAIN_CHANGES.contains(name)
        }
    }
}

void installed() { updateVersion() }
void updated() {
    updateVersion()
    // Start fresh with the new logging choices
    unschedule("logSummary")
    state.remove("toLog")
    ["logLevel", "logItems"].each { device.removeSetting(it) }   // used in 1.1.0 and 1.2.0
}

private void updateVersion() {
    if (device.getDataValue("driverVersion") != DRIVER_VERSION) device.updateDataValue("driverVersion", DRIVER_VERSION)
}

void refresh() { send("requestPoll") }

// Every command goes through here
private void send(String method, Object... args) {
    if (!parent) {
        log.warn "${device.displayName}: the Nest Thermostat Connect app wasn't found, command ignored"
        return
    }
    if (method == "requestPoll") parent.requestPoll()
    else if (method == "mode") parent.childSetMode(device.deviceNetworkId, args[0])
    else if (method == "eco") parent.childSetEco(device.deviceNetworkId, args[0])
    else if (method == "fan") parent.childSetFan(device.deviceNetworkId, args[0])
    else if (method == "temps") parent.childSetpoints(device.deviceNetworkId, args[0], args[1])
}

private boolean isNumber(v) { return v != null && v.toString().isBigDecimal() }

/* ---- Mode ---- */

void setThermostatMode(mode) {
    if (mode) send("mode", mode.toString())
    else log.warn "${device.displayName}: no mode given"
}
void heat() { setThermostatMode("heat") }
void cool() { setThermostatMode("cool") }
void auto() { setThermostatMode("auto") }
void off()  { setThermostatMode("off") }
void emergencyHeat() { notSupported("Emergency heat") }

void ecoOn()  { send("eco", true) }
void ecoOff() { send("eco", false) }

/* ---- Setpoints (in the hub's temperature scale) ---- */

void setHeatingSetpoint(temp) { if (goodTemp(temp)) send("temps", temp.toString().toBigDecimal(), null) }
void setCoolingSetpoint(temp) { if (goodTemp(temp)) send("temps", null, temp.toString().toBigDecimal()) }
void setHeatCoolSetpoints(heatTemp, coolTemp) {
    if (goodTemp(heatTemp) && goodTemp(coolTemp)) send("temps", heatTemp.toString().toBigDecimal(), coolTemp.toString().toBigDecimal())
}

private boolean goodTemp(temp) {
    if (isNumber(temp)) return true
    log.warn "${device.displayName}: '${temp}' isn't a temperature, command ignored"
    return false
}

/* ---- Fan (Google only offers a timer, not "always on") ---- */

void setThermostatFanMode(mode) {
    if (mode == "auto") fanAuto()
    else if (mode == "on") fanOn()
    else notSupported("Fan mode '${mode}'")
}
void fanOn()   { runFan(settings.fanMinutes ?: 15) }
void fanAuto() { send("fan", 0) }
void fanCirculate() { notSupported("Fan circulate") }
void runFan(minutes) {
    int m = Math.max(1, Math.min(720, isNumber(minutes) ? minutes.toString().toBigDecimal().intValue() : 15))
    send("fan", m)
}

void setSchedule(schedule) { notSupported("Setting a schedule") }

private void notSupported(String what) {
    log.warn "${device.displayName}: ${what} isn't available through Google's Nest API"
}

/* ---- Called by the app ---- */

void applyEvents(List events) {
    events.each { Map e ->
        if (e.value == null) return
        if (same(device.currentValue(e.name as String), e.value)) return
        String text = "${device.displayName} ${e.name} is ${e.value}${e.unit ?: ''}"
        sendEvent(e + [descriptionText: text])
        logChange(e.name as String, text)
    }
}

/* ---- Logging ---- */

private boolean wantsLog(String name) {
    if (settings.logChanges == false || !LOG_ITEMS.containsKey(name)) return false
    def choice = settings["log_${name}".toString()]
    return choice == null ? MAIN_CHANGES.contains(name) : choice.toString() == "true"
}

private void logChange(String name, String text) {
    if (!wantsLog(name)) return
    int minutes = (settings.logEvery ?: "0") as int
    if (minutes == 0) {
        log.info text
        return
    }
    List waiting = state.toLog ?: []
    if (!waiting) runIn(minutes * 60, "logSummary")
    if (!waiting.contains(name)) state.toLog = waiting + [name]
}

// One line with the latest value of everything that changed since the last one
void logSummary() {
    List names = (state.toLog ?: []).findAll { wantsLog(it as String) }
    state.remove("toLog")
    if (names) log.info "${device.displayName}: " + names.collect { String n ->
        def latest = device.currentState(n)
        return "${LOG_ITEMS[n]} ${latest?.value}${latest?.unit ?: ''}"
    }.join(", ")
}

private boolean same(a, b) {
    if (a == null) return false
    if (isNumber(a) && isNumber(b)) return a.toString().toBigDecimal().compareTo(b.toString().toBigDecimal()) == 0
    return a.toString() == b.toString()
}
