package com.sofaradio.tv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class RoomProtocolUtilsTest {
    @Test
    public void tokenComparisonRequiresExactMatch() {
        assertTrue(RoomProtocolUtils.constantTimeEquals("room-token", "room-token"));
        assertFalse(RoomProtocolUtils.constantTimeEquals("room-token", "room-Token"));
        assertFalse(RoomProtocolUtils.constantTimeEquals("short", "longer"));
        assertFalse(RoomProtocolUtils.constantTimeEquals(null, "room-token"));
        assertFalse(RoomProtocolUtils.constantTimeEquals("room-token", null));
    }

    @Test
    public void fileNameSanitizerRemovesDirectoriesAndUnsafeCharacters() {
        assertEquals("my_track.mp3",
                RoomProtocolUtils.sanitizeFileName("C:\\Music\\my:track.mp3"));
        assertEquals("трек 01.flac",
                RoomProtocolUtils.sanitizeFileName("/storage/music/трек 01.flac"));
    }

    @Test
    public void fileNameSanitizerHandlesMissingInput() {
        assertEquals("", RoomProtocolUtils.sanitizeFileName(null));
        assertEquals("", RoomProtocolUtils.sanitizeFileName("   "));
    }

    @Test
    public void supportedAudioExtensionsAreCaseInsensitive() {
        assertTrue(RoomProtocolUtils.isAudioExtension("track.MP3"));
        assertTrue(RoomProtocolUtils.isAudioExtension("track.m4a"));
        assertTrue(RoomProtocolUtils.isAudioExtension("track.AAC"));
        assertTrue(RoomProtocolUtils.isAudioExtension("track.wav"));
        assertTrue(RoomProtocolUtils.isAudioExtension("track.ogg"));
        assertTrue(RoomProtocolUtils.isAudioExtension("track.FLAC"));
        assertTrue(RoomProtocolUtils.isAudioExtension("track.opus"));
        assertTrue(RoomProtocolUtils.isAudioExtension("track.wma"));
    }

    @Test
    public void unsupportedAudioExtensionsAreRejected() {
        assertFalse(RoomProtocolUtils.isAudioExtension("document.pdf"));
        assertFalse(RoomProtocolUtils.isAudioExtension("track.mp3.exe"));
        assertFalse(RoomProtocolUtils.isAudioExtension(""));
        assertFalse(RoomProtocolUtils.isAudioExtension(null));
    }

    @Test
    public void uploadSizeMustBePositiveAndAtMostOneHundredMiB() {
        assertFalse(RoomProtocolUtils.isValidUploadSize(0));
        assertFalse(RoomProtocolUtils.isValidUploadSize(-1));
        assertTrue(RoomProtocolUtils.isValidUploadSize(1));
        assertTrue(RoomProtocolUtils.isValidUploadSize(RoomProtocolUtils.MAX_UPLOAD_BYTES));
        assertFalse(RoomProtocolUtils.isValidUploadSize(RoomProtocolUtils.MAX_UPLOAD_BYTES + 1));
    }

    @Test
    public void clientNameIsTrimmedAndControlCharactersAreCollapsed() {
        assertEquals("Android Phone",
                RoomProtocolUtils.normalizeClientName("  Android\nPhone  "));
        assertEquals("Устройство", RoomProtocolUtils.normalizeClientName(null));
        assertEquals("Устройство", RoomProtocolUtils.normalizeClientName("  "));
    }

    @Test
    public void clientNameIsLimitedToFortyTwoCharacters() {
        String value = "12345678901234567890123456789012345678901234567890";
        assertEquals(42, RoomProtocolUtils.normalizeClientName(value).length());
    }

    @Test
    public void onlyWifiAndEthernetAreTreatedAsLocalLanTransports() {
        assertTrue(RoomProtocolUtils.isLocalLanTransport(true, false));
        assertTrue(RoomProtocolUtils.isLocalLanTransport(false, true));
        assertTrue(RoomProtocolUtils.isLocalLanTransport(true, true));
        assertFalse(RoomProtocolUtils.isLocalLanTransport(false, false));
    }

    @Test
    public void queueSelectionAcceptsOnlyNonNegativeIndexes() {
        assertTrue(RoomProtocolUtils.isValidQueueIndex(0));
        assertTrue(RoomProtocolUtils.isValidQueueIndex(8));
        assertFalse(RoomProtocolUtils.isValidQueueIndex(-1));
    }

    @Test
    public void onlyPlaybackTransportActionsAreAccepted() {
        assertTrue(RoomProtocolUtils.isTransportAction("play"));
        assertTrue(RoomProtocolUtils.isTransportAction("pause"));
        assertTrue(RoomProtocolUtils.isTransportAction("toggle"));
        assertTrue(RoomProtocolUtils.isTransportAction("next"));
        assertTrue(RoomProtocolUtils.isTransportAction("previous"));
        assertFalse(RoomProtocolUtils.isTransportAction("delete"));
        assertFalse(RoomProtocolUtils.isTransportAction("upload"));
        assertFalse(RoomProtocolUtils.isTransportAction(null));
    }
}
