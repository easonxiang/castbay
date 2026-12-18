package com.weenas.castbay.service

import org.junit.Assert.assertEquals
import org.junit.Test

class BrowserCastDataChannelPolicyTest {
    @Test fun photoAndScreenMetadataChannelsRemainRecognized() {
        assertEquals(BrowserCastDataChannelPolicy.Kind.PHOTO, BrowserCastDataChannelPolicy.classify("castbay-photo-v1"))
        assertEquals(BrowserCastDataChannelPolicy.Kind.SCREEN_METADATA, BrowserCastDataChannelPolicy.classify("castbay-screen-metadata"))
    }

    @Test fun fileSpaceAndUnknownChannelsAreIgnored() {
        assertEquals(BrowserCastDataChannelPolicy.Kind.IGNORE, BrowserCastDataChannelPolicy.classify("castbay-file-space-v1"))
        assertEquals(BrowserCastDataChannelPolicy.Kind.IGNORE, BrowserCastDataChannelPolicy.classify("unknown-channel"))
    }
}
