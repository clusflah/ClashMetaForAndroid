package com.github.kr328.clash

import com.github.kr328.clash.design.HelpDesign
import com.github.kr328.clash.util.LinkOpener
import kotlinx.coroutines.isActive

class HelpActivity : BaseActivity<HelpDesign>() {
    override suspend fun main() {
        val design = HelpDesign(this) {
            LinkOpener.openUrl(this, it.toString())
        }

        setContentDesign(design)

        while (isActive) {
            events.receive()
        }
    }
}
