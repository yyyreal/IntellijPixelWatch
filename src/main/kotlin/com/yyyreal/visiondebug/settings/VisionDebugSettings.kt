package com.yyyreal.visiondebug.settings

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.util.xmlb.XmlSerializerUtil
import com.yyyreal.visiondebug.model.ColormapType

@State(
    name = "com.yyyreal.visiondebug.settings.VisionDebugSettings",
    storages = [Storage("VisionDebugSettings.xml")]
)
class VisionDebugSettings : PersistentStateComponent<VisionDebugSettings.State> {

    data class State(
        /** Default NumPy 3/4-channel order: true = BGR (OpenCV convention), false = RGB */
        var defaultNumpyBgr: Boolean = true,
        /** Enable automatic refresh of pinned/active tabs when debugger pauses on step/breakpoint */
        var defaultAutoRefresh: Boolean = false,
        /** Prefer fast local binary temp file transfer over in-band transfer */
        var preferFastLocalFileTransfer: Boolean = true,
        /** Maximum raw payload size in MB before blocking accidental multi-GB transfers */
        var maxTransferSizeMb: Int = 256,
        /** Default colormap for single-channel images */
        var defaultColormap: String = ColormapType.GRAY.name,
        /** Show pixel grid and numeric values when zoomed in */
        var showPixelValuesOnZoom: Boolean = true,
        /** Evaluation timeout in seconds */
        var evaluationTimeoutSeconds: Int = 15,
        /** UI language: AUTO (follow IDE), ZH_CN, or EN */
        var uiLanguage: String = "AUTO",
        /** Show extraction & render performance timing in the bottom info bar (hidden by default) */
        var showPerformanceMetrics: Boolean = false
    )

    private var state = State()

    override fun getState(): State = state

    override fun loadState(state: State) {
        XmlSerializerUtil.copyBean(state, this.state)
    }

    companion object {
        fun getInstance(): VisionDebugSettings =
            ApplicationManager.getApplication().getService(VisionDebugSettings::class.java)
    }
}
