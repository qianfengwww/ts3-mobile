package io.github.ts3mobile.app.service

internal class CaptureRouteTracker {
    data class Change(val inputChanged: Boolean)

    private var selectedRoute: Int? = null
    private var inputDevice: Int? = null
    private var systemCall: Boolean = false

    @Synchronized fun update(
        selectedRoute: Int,
        inputDevice: Int?,
        systemCall: Boolean = false,
    ): Change? {
        val changed =
            this.selectedRoute != selectedRoute ||
                this.inputDevice != inputDevice ||
                this.systemCall != systemCall
        val inputChanged = this.inputDevice != inputDevice
        this.selectedRoute = selectedRoute
        this.inputDevice = inputDevice
        this.systemCall = systemCall
        return if (changed) Change(inputChanged) else null
    }
}
