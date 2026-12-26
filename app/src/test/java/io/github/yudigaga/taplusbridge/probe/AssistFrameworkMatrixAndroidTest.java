package io.github.yudigaga.taplusbridge.probe;

import android.app.assist.AssistStructure;
import android.view.ViewStructure;
import android.widget.TextView;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE)
public final class AssistFrameworkMatrixAndroidTest {
    @Test public void frameworkSeparatesNormalTranslationFromAnAssistBlockedFlag() throws Exception {
        TextView view = new TextView(RuntimeEnvironment.getApplication());
        view.setText("https://example.test/owned?q=one");
        view.layout(20, 100, 240, 180);
        var identity = capture(view);
        assertFalse(identity.isAssistBlocked());
        assertFalse(asNode(identity).blocked());

        view.setTranslationY(36);
        var translated = capture(view);
        assertFalse(translated.isAssistBlocked());
        assertNotNull(translated.getTransformation());
        assertFalse(translated.getTransformation().isIdentity());
        assertEquals(identity.getText().toString(), translated.getText().toString());
        assertTrue(asNode(translated).blocked());
    }

    private static AssistStructure.ViewNode capture(TextView view) throws Exception {
        Class<?> builderType = Class.forName("android.app.assist.AssistStructure$ViewNodeBuilder");
        Constructor<?> factory = builderType.getDeclaredConstructor(
                AssistStructure.class, AssistStructure.ViewNode.class, boolean.class);
        factory.setAccessible(true);
        Constructor<AssistStructure.ViewNode> emptyNode = AssistStructure.ViewNode.class.getDeclaredConstructor();
        emptyNode.setAccessible(true);
        ViewStructure builder = (ViewStructure) factory.newInstance(
                new AssistStructure(), emptyNode.newInstance(), false);
        view.onProvideStructure(builder);
        Method node = builderType.getDeclaredMethod("getViewNode");
        node.setAccessible(true);
        return (AssistStructure.ViewNode) node.invoke(builder);
    }

    private static AssistContentExtractor.Node asNode(AssistStructure.ViewNode node) throws Exception {
        Class<?> adapter = Class.forName(AssistContentExtractor.class.getName() + "$StructureNode");
        Constructor<?> factory = adapter.getDeclaredConstructor(AssistStructure.ViewNode.class);
        factory.setAccessible(true);
        return (AssistContentExtractor.Node) factory.newInstance(node);
    }
}
