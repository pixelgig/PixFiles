import java.nio.file.Files;
import java.nio.file.Path;
import static dev.fast.files.FileRulesKt.*;

public class FileRulesTest {
    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("pixfiles-rules");
        try {
            var media = Files.createDirectories(root.resolve("Android/media/com.whatsapp/WhatsApp/Media"));
            var pin = Files.createDirectory(root.resolve("custom"));
            assert resolve(root.toFile(),"com.whatsapp",null).get(0).equals(media.toFile());
            assert resolve(root.toFile(),"com.whatsapp",pin.toString()).get(0).equals(pin.toFile());
            assert resolve(root.toFile(),"uninstalled",null).isEmpty();
            assert rank("v0.10") > rank("0.2");
            assert rank("v0.2.1") > rank("0.2");
            var original = Files.writeString(root.resolve("original"),"new");
            var trashed = Files.writeString(root.resolve("trashed"),"old");
            try {
                restorePath(trashed.toFile(),original.toFile());
                throw new AssertionError("Overwrote an occupied destination");
            } catch (IllegalStateException expected) {
                assert Files.readString(original).equals("new");
                assert Files.readString(trashed).equals("old");
            }
            Files.delete(original);
            restorePath(trashed.toFile(),original.toFile());
            assert Files.readString(original).equals("old");
            Files.createSymbolicLink(pin.resolve("outside"),original);
            deleteTree(pin);
            assert Files.exists(original);
            System.out.println("Passed folder discovery, pin priority, version ordering, restore and link tests");
        } finally {
            deleteTree(root);
        }
    }
}
