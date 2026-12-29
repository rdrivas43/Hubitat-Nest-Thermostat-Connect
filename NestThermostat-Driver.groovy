/**
 *  Nest Thermostat Connect - Thermostat (child device)
 *  https://github.com/rdrivas43/Hubitat-Nest-Thermostat-Connect
 *  License: GPL-3.0
 *
 *  Version: 1.0.0
 *  Changelog:
 *    1.0.0 (2026-12-28) - Initial release.
 *
 *  Created by the "Nest Thermostat Connect" app, one per selected thermostat.
 *  Don't add this device by hand; the app does all the talking to Google.
 */
import groovy.transform.Field

@Field static final String DRIVER_VERSION = "1.0.0"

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
        input "txtEnable", "bool", title: "Log changes", defaultValue: true
    }
}

void installed() { updateVersion() }
void updated()   { updateVersion() }

private void updateVersion() {
    if (device.getDataValue("driverVersion") != DRIVER_VERSION) device.updateDataValue("driverVersion", DRIVER_VERSION)
}

void refresh() { parent.requestPoll() }

/* ---- Mode ---- */

void setThermostatMode(mode) { parent.childSetMode(device.deviceNetworkId, mode as String) }
void heat() { setThermostatMode("heat") }
void cool() { setThermostatMode("cool") }
void auto() { setThermostatMode("auto") }
void off()  { setThermostatMode("off") }
void emergencyHeat() { notSupported("Emergency heat") }

void ecoOn()  { parent.childSetEco(device.deviceNetworkId, true) }
void ecoOff() { parent.childSetEco(device.deviceNetworkId, false) }

/* ---- Setpoints (in the hub's temperature scale) ---- */

void setHeatingSetpoint(temp) { parent.childSetpoints(device.deviceNetworkId, temp, null) }
void setCoolingSetpoint(temp) { parent.childSetpoints(device.deviceNetworkId, null, temp) }
void setHeatCoolSetpoints(heatTemp, coolTemp) { parent.childSetpoints(device.deviceNetworkId, heatTemp, coolTemp) }

/* ---- Fan (Google only offers a timer, not "always on") ---- */

void setThermostatFanMode(mode) {
    if (mode == "auto") fanAuto()
    else if (mode == "on") fanOn()
    else notSupported("Fan mode '${mode}'")
}
void fanOn()   { runFan(settings.fanMinutes ?: 15) }
void fanAuto() { parent.childSetFan(device.deviceNetworkId, 0) }
void fanCirculate() { notSupported("Fan circulate") }
void runFan(minutes) {
    int m = Math.max(1, Math.min(720, minutes as int))
    parent.childSetFan(device.deviceNetworkId, m)
}

void setSchedule(schedule) { notSupported("Setting a schedule") }

private void notSupported(String what) {
    log.warn "${device.displayName}: ${what} isn't available through Google's Nest API"
}

/* ---- Called by the app ---- */

void applyEvents(List events) {
    events.each { Map e ->
        if (e.value == null) return
        if (device.currentValue(e.name as String)?.toString() == e.value.toString()) return
        String text = "${device.displayName} ${e.name} is ${e.value}${e.unit ?: ''}"
        sendEvent(e + [descriptionText: text])
        if (settings.txtEnable != false && !(e.name in ["supportedThermostatModes", "supportedThermostatFanModes"])) log.info text
    }
}
