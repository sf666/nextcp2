package nextcp.upnp.device.mediaserver;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.jupnp.support.model.DIDLContent;
import org.jupnp.support.model.Res;
import org.jupnp.support.model.item.Item;
import org.junit.jupiter.api.Test;

class TestRecordingPlaceholder {
    private DIDLContent content(String url, long size) {
        Res resource = new Res();
        resource.setValue(url);
        resource.setSize(size);
        Item item = new Item();
        item.addResource(resource);
        DIDLContent content = new DIDLContent();
        content.addItem(item);
        return content;
    }

    @Test
    void onlySmallOriginalResourceCanBeAnUploadPlaceholder() {
        assertTrue(UmsServerDevice.isUploadPlaceholder(content("http://localhost/variant/original/file.flac", 17)));
        assertFalse(UmsServerDevice.isUploadPlaceholder(content("http://localhost/variant/original/file.flac", 10000)));
        assertFalse(UmsServerDevice.isUploadPlaceholder(content("http://localhost/variant/flac/file.flac", 17)));
        assertFalse(UmsServerDevice.isUploadPlaceholder(new DIDLContent()));
    }
}
