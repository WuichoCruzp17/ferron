import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.*;
import org.pentaho.di.core.KettleEnvironment;
import org.pentaho.di.core.Props;
import org.pentaho.di.core.plugins.*;
import org.pentaho.di.core.xml.XMLHandler;
import org.pentaho.di.repository.Repository;
import org.pentaho.di.trans.TransMeta;
import org.pentaho.di.trans.step.*;
import org.pentaho.di.ui.core.PropsUI;
import java.lang.reflect.Proxy;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

public class DialogSmoke {
    private static Control find(Composite parent, String id) {
        for (Control child : parent.getChildren()) {
            if (id.equals(child.getData("id"))) return child;
            if (child instanceof Composite) {
                Control nested = find((Composite) child, id);
                if (nested != null) return nested;
            }
        }
        return null;
    }

    private static void edit(Shell parent, TransMeta trans, StepMetaInterface input, int pass) throws Exception {
        PluginRegistry registry = PluginRegistry.getInstance();
        PluginInterface plugin = registry.getPlugin(StepPluginType.class, input);
        String name = plugin.getClassMap().get(StepDialogInterface.class);
        if (name == null) name = input.getDialogClassName();
        Class<?> dialog = (Class<?>) registry.getClass(plugin, name);
        StepDialogInterface step = (StepDialogInterface) dialog
                .getConstructor(Shell.class, Object.class, TransMeta.class, String.class)
                .newInstance(parent, input, trans, "Ferron CSV Input");
        String original = input.getXML();
        Display display = parent.getDisplay();
        display.asyncExec(() -> {
            Shell shell = parent.getShells()[0];
            Text config = (Text) find(shell, "config");
            Text size = (Text) find(shell, "size");
            Combo mode = (Combo) find(shell, "transport");
            Button ahead = (Button) find(shell, "prefetch");
            Button profile = (Button) find(shell, "profile");
            Button ok = shell.getDefaultButton();
            if (pass == 0) {
                if (!"2".equals(size.getText())) throw new AssertionError("Legacy size");
                String json = config.getText();
                config.setText("{");
                if (size.isEnabled()) throw new AssertionError("Incomplete JSON");
                config.setText(json.replace("\"chunkSize\": 2", "\"chunkSize\": 20"));
                if (!"20".equals(size.getText())) throw new AssertionError("JSON to field");
                size.setText("0");
                if (ok.isEnabled()) throw new AssertionError("Zero accepted");
                size.setText("5000");
                size.notifyListeners(SWT.FocusOut, new Event());
                if (!config.getText().contains("\"csvOptions\"") ||
                        !config.getText().contains("\"chunkSize\": 5000"))
                    throw new AssertionError("CSV read limit");
                size.setText("500");
                if (mode.getSelectionIndex() != 0) throw new AssertionError("Legacy JSON");
                mode.select(1);
                ahead.setSelection(true);
                profile.setSelection(true);
            } else {
                boolean enabled = pass != 3;
                if (!"500".equals(size.getText()) || ahead.getSelection() != enabled ||
                        profile.getSelection() != enabled) throw new AssertionError("Reopen pass " + pass);
                if (mode.getSelectionIndex() != (enabled ? 1 : 0)) throw new AssertionError("Mode");
                mode.select(0);
                ahead.setSelection(false);
                profile.setSelection(false);
                if (pass == 1) {
                    size.setText("42");
                    ((Button)find(shell, "cancel")).notifyListeners(SWT.Selection, new Event());
                    return;
                }
            }
            ok.notifyListeners(SWT.Selection, new Event());
        });
        String result = step.open();
        if (pass == 1) {
            if (result != null || !original.equals(input.getXML())) throw new AssertionError("Cancel");
        } else if (!"Ferron CSV Input".equals(result)) throw new AssertionError("Did not save");
    }

    private static void repository(StepMetaInterface input) throws Exception {
        Map<String,String> attrs = new HashMap<>();
        Repository repo = (Repository)Proxy.newProxyInstance(Repository.class.getClassLoader(),
                new Class<?>[]{Repository.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "saveStepAttribute": attrs.put((String)args[2], String.valueOf(args[3])); return null;
                        case "getStepAttributeBoolean": return Boolean.parseBoolean(attrs.get(args[1]));
                        case "getStepAttributeString": return attrs.get(args[1]);
                        default: throw new UnsupportedOperationException(method.getName());
                    }
                });
        String xml = input.getXML();
        input.saveRep(repo, null, null, null);
        input.setDefault();
        input.readRep(repo, null, null, new ArrayList<>());
        if (!xml.equals(input.getXML())) throw new AssertionError("Repository round trip");
    }

    public static void main(String[] args) {
        try {
            KettleEnvironment.init();
            Display display = new Display();
            PropsUI.init(display, Props.TYPE_PROPERTIES_SPOON);
            TransMeta trans = new TransMeta(Paths.get("pentaho/example/FerronDemo.ktr").toAbsolutePath().toString());
            StepMetaInterface input = trans.findStep("Ferron CSV Input").getStepMetaInterface();
            Shell parent = new Shell(display);
            display.addFilter(SWT.Show, event -> {
                if (event.widget instanceof Shell) ((Shell)event.widget).setLocation(-20000, -20000);
            });
            display.timerExec(10000, () -> { if (!parent.isDisposed()) parent.dispose(); });
            for (int pass = 0; pass < 4; pass++) {
                if (pass == 3) {
                    System.setProperty("FERRON_PREFETCH", "true");
                    trans.setVariable("FERRON_PROFILE", "true");
                }
                edit(parent, trans, input, pass);
                String xml = input.getXML();
                input.setDefault();
                input.loadXML(XMLHandler.loadXMLString("<step>" + xml + "</step>").getDocumentElement(),
                        new ArrayList<>(), (org.pentaho.metastore.api.IMetaStore)null);
                repository(input);
            }
            parent.dispose();
            display.dispose();
            System.out.println("Spoon dialog, XML and repository round trips passed");
            System.exit(0);
        } catch (Throwable e) {
            e.printStackTrace();
            System.exit(1);
        }
    }
}
