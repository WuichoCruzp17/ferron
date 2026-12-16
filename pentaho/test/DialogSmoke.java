import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.*;
import org.pentaho.di.core.KettleEnvironment;
import org.pentaho.di.core.Props;
import org.pentaho.di.core.plugins.*;
import org.pentaho.di.trans.TransMeta;
import org.pentaho.di.trans.step.*;
import org.pentaho.di.ui.core.PropsUI;
import java.nio.file.Paths;

public class DialogSmoke {
    public static void main(String[] args) {
        try {
            KettleEnvironment.init();
            Display display = new Display();
            PropsUI.init(display, Props.TYPE_PROPERTIES_SPOON);
            TransMeta trans = new TransMeta(Paths.get("pentaho/example/FerronDemo.ktr").toAbsolutePath().toString());
            StepMetaInterface input = trans.findStep("Ferron CSV Input").getStepMetaInterface();
            Shell parent = new Shell(display);
            // Match SpoonStepsDelegate.getStepDialog in PDI 8.3, including its fallback.
            PluginRegistry registry = PluginRegistry.getInstance();
            PluginInterface plugin = registry.getPlugin(StepPluginType.class, input);
            String name = plugin.getClassMap().get(StepDialogInterface.class);
            if (name == null) name = input.getDialogClassName();
            Class<?> dialog = (Class<?>) registry.getClass(plugin, name);
            StepDialogInterface step = (StepDialogInterface) dialog
                    .getConstructor(Shell.class, Object.class, TransMeta.class, String.class)
                    .newInstance(parent, input, trans, "Ferron CSV Input");
            display.addFilter(SWT.Show, event -> {
                if (event.widget instanceof Shell) ((Shell)event.widget).setLocation(-20000, -20000);
            });
            display.asyncExec(() -> {
                for (Shell shell : parent.getShells()) {
                    Button ok = shell.getDefaultButton();
                    if (ok != null) ok.notifyListeners(SWT.Selection, new Event());
                }
            });
            display.timerExec(5000, () -> { if (!parent.isDisposed()) parent.dispose(); });
            String result = step.open();
            if (!"Ferron CSV Input".equals(result)) throw new AssertionError("Dialog did not save");
            parent.dispose();
            display.dispose();
            System.out.println("Spoon dialog passed");
            System.exit(0);
        } catch (Throwable e) {
            e.printStackTrace();
            System.exit(1);
        }
    }
}
