package com.github.andreyasadchy.xtra.ui.main

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UpdateCheckTest {

    private fun parse(body: String) = MainViewModel.parseUpdatePayload(Json, body, 0L, installedVersion = "1.0.0-tv")

    private fun release(tag: String) = """[{"tag_name":"$tag","name":"$tag","body":"- change","assets":[
        {"content_type":"application/vnd.android.package-archive","browser_download_url":"https://example.invalid/a.apk","size":1}]}]"""

    @Test
    fun noReleaseMeansNoUpdate() {
        // GitHub answers of a repository without releases: an empty list, or 404 for /releases/latest and private repositories
        assertNull(parse("[]"))
        assertNull(parse("""{"message":"Not Found","status":"404"}"""))
    }

    @Test
    fun onlyANewerVersionIsAnUpdate() {
        assertNull(parse(release("v1.0.0")))
        assertEquals("https://example.invalid/a.apk", parse(release("v1.0.1"))?.downloadUrl)
    }
}
