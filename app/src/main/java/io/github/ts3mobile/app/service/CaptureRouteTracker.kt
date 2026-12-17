package io.github.ts3mobile.app.service

internal class CaptureRouteTracker {
    data class Change(
        val inputChanged: Boolean,
        val systemCallChanged: Boolean = false,
    )

    private var selectedRoute: Int? = null
    private var inputDevice: Int? = null
    private var settledSystemCall: Boolean = false
    private var hasSettled: Boolean = false

    @Synchronized fun update(
        selectedRoute: Int,
        inputDevice: Int?,
        systemCall: Boolean = false,
        switching: Boolean = false,
    ): Change? {
        val systemCallChanged =
            if (!switching) {
                val transitioned = hasSettled && settledSystemCall != systemCall
                settledSystemCall = systemCall
                hasSettled = true
                transitioned
            } else {
                false
            }
        val changed =
            this.selectedRoute != selectedRoute ||
                this.inputDevice != inputDevice ||
                systemCallChanged
        val inputChanged = this.inputDevice != inputDevice
        this.selectedRoute = selectedRoute
        this.inputDevice = inputDevice
        return if (changed) Change(inputChanged = inputChanged, systemCallChanged = systemCallChanged) else null
    }
}
