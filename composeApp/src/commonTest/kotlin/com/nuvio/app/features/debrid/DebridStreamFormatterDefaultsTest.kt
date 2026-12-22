package com.nuvio.app.features.debrid

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Desktop adaptation of NuvioMobile-Enhanced's
 * DebridStreamFormatterDefaultsTest. The Enhanced version does not port
 * verbatim: Desktop has no PREVIOUS_NAME_TEMPLATE and no
 * DebridStreamFormatter.render(settings, values) entry point, and its
 * default name template always appends "Instant". This pins the Desktop
 * default template's rendering through the template engine instead.
 */
class DebridStreamFormatterDefaultsTest {
    private val engine = DebridStreamTemplateEngine()

    private fun renderName(resolution: String?, service: String?): String =
        engine.render(
            DebridSettings().streamNameTemplate,
            mapOf(
                "stream.resolution" to resolution,
                "service.shortName" to service,
            ),
        )

    @Test
    fun defaultSettingsUseTheDefaultTemplates() {
        val defaults = DebridSettings()
        assertEquals(DebridStreamFormatterDefaults.NAME_TEMPLATE, defaults.streamNameTemplate)
        assertEquals(
            DebridStreamFormatterDefaults.DESCRIPTION_TEMPLATE,
            defaults.streamDescriptionTemplate,
        )
    }

    @Test
    fun defaultNameShowsResolutionAndService() {
        assertEquals("1080p TB Instant", renderName(resolution = "1080p", service = "TB"))
        assertEquals("2160p PM Instant", renderName(resolution = "2160p", service = "PM"))
    }

    @Test
    fun defaultNameFallsBackWhenValuesAreMissing() {
        // No service short name: generic cloud label, never a blank gap.
        assertEquals("1080p Cloud Instant", renderName(resolution = "1080p", service = null))
        assertEquals("1080p Cloud Instant", renderName(resolution = "1080p", service = ""))
        // No resolution: no leading space or placeholder text.
        assertEquals("TB Instant", renderName(resolution = null, service = "TB"))
        assertEquals("Cloud Instant", renderName(resolution = null, service = null))
    }
}
