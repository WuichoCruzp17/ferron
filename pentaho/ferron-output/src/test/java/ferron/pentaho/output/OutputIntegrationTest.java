package ferron.pentaho.output;

import java.nio.file.*;
import java.sql.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import org.pentaho.di.core.KettleEnvironment;
import org.pentaho.di.core.database.*;
import org.pentaho.di.trans.*;
import org.pentaho.di.trans.steps.tableoutput.TableOutputMeta;

import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.*;
import org.pentaho.di.core.plugins.*;
import org.pentaho.di.trans.step.StepDialogInterface;
import org.pentaho.di.trans.step.StepMeta;
import org.pentaho.di.trans.step.StepErrorMeta;
import org.pentaho.di.trans.step.RowAdapter;
import org.pentaho.di.trans.steps.dummytrans.DummyTransMeta;
import org.pentaho.di.core.row.RowMetaInterface;

public class OutputIntegrationTest {
    private static final String URL = "jdbc:h2:mem:output";

    private static void run(Path dir, boolean ferron, Statement sql) throws Exception {
        String xml = new String(Files.readAllBytes(dir.resolve("FerronDemo.ktr")), UTF_8)
                .replace("<type>Dummy</type>", "<type>FerronOutput</type>");
        if (!ferron) {
            String fields = "";
            for (String name : new String[]{"id","name","balance","active"})
                fields += "<field><name>" + name + "</name><type>String</type></field>";
            xml = xml.substring(0, xml.indexOf("<type>FerronInput")) +
                    "<type>CsvInput</type><copies>1</copies><filename>" +
                    "${Internal.Transformation.Filename.Directory}/customers.csv</filename>" +
                    "<buffer_size>50000</buffer_size><header>Y</header><separator>,</separator><enclosure>&quot;</enclosure>" +
                    "<encoding>UTF-8</encoding><lazy_conversion>Y</lazy_conversion>" +
                    "<fields>" + fields + "</fields>" + xml.substring(xml.indexOf("<GUI>"));
        }
        Path file = dir.resolve("roundtrip.ktr");
        Files.write(file, xml.getBytes(UTF_8));
        TransMeta meta = new TransMeta(file.toString());
        DatabaseMeta db = new DatabaseMeta("Local", "GENERIC", "Native", "", "", "", "sa", "");
        db.getAttributes().setProperty(GenericDatabaseMeta.ATRRIBUTE_CUSTOM_URL, URL);
        db.getAttributes().setProperty(GenericDatabaseMeta.ATRRIBUTE_CUSTOM_DRIVER_CLASS, "org.h2.Driver");
        meta.addDatabase(db);
        TableOutputMeta step = (TableOutputMeta)meta.findStep("Valid rows").getStepMetaInterface();
        if (!step.getXML().contains("<ferron_write_mode>BATCH</ferron_write_mode>"))
            throw new AssertionError("Legacy mode changed");
        if (!step.getXML().contains("<ferron_length_validation><enabled>N</enabled>"))
            throw new AssertionError("Legacy length validation enabled");
        if (!step.getXML().contains("<ferron_metadata_cache><version>1</version>") || !step.getXML().contains("<enabled>N</enabled>")) throw new AssertionError("Legacy cache enabled");
        if (!step.getXML().contains("<ferron_adaptive_batches>N</ferron_adaptive_batches>"))
            throw new AssertionError("Legacy steps must keep fixed batches");
        step.setDefault();
        if (!step.getXML().contains("<ferron_adaptive_batches>N</ferron_adaptive_batches>"))
            throw new AssertionError("New steps must keep fixed batches");
        if (!step.getXML().contains("<enabled>Y</enabled>")) throw new AssertionError("New cache disabled");
        if (step.truncateTable()) throw new AssertionError("Truncate must default to off");
        step.setTruncateTable(!ferron && !Boolean.getBoolean("test.platform"));
        step.setDatabaseMeta(db);
        step.setSchemaName("PUBLIC");
        step.setTableName("ITEMS");
        step.setCommitSize(2);
        step.setFieldStream(new String[]{"name","id"});
        step.setFieldDatabase(new String[]{"LABEL","ID"});
        String configured = meta.getXML();
        if (!configured.contains("<ferron_stream_buffer_kib>256</ferron_stream_buffer_kib>"))
            throw new AssertionError("Default buffer changed");
        if (Boolean.getBoolean("test.platform")) {
            String pan = configured.replace(URL, "jdbc:h2:./pan-test")
                    .replace("<ferron_operation>INSERT</ferron_operation>",
                            "<ferron_operation>UPSERT</ferron_operation>")
                    .replaceFirst("(?s)<ferron_key_columns[^>]*?>.*?</ferron_key_columns>|<ferron_key_columns */>",
                            "<ferron_key_columns>ID</ferron_key_columns>")
                    .replace("<truncate>Y</truncate>", "<truncate>N</truncate>");
            Files.write(dir.resolve("pan.ktr"), pan.getBytes(UTF_8));
        }
        String withInterval = configured.replace("<ferron_stream_buffer_kib>256",
                "<ferron_stream_buffer_kib>4096").replaceFirst("(?s)<ferron_stream_commit[^>]*>.*?</ferron_stream_commit>|<ferron_stream_commit\\s*/>",
                "<ferron_stream_commit>100000</ferron_stream_commit>");
        for (String key : new String[]{"ferron_binary_copy","ferron_double_buffer"}) {
            if (!configured.contains("<" + key + ">N</" + key + ">")) throw new AssertionError(key);
            withInterval = withInterval.replace("<" + key + ">N", "<" + key + ">Y");
        }
        Files.write(file, withInterval.getBytes(UTF_8));
        TransMeta streaming = new TransMeta(file.toString());
        for (String key : new String[]{"ferron_binary_copy","ferron_double_buffer"})
            if (!streaming.getXML().contains("<" + key + ">Y</" + key + ">")) throw new AssertionError(key);
        if (!streaming.getXML().contains("<ferron_stream_buffer_kib>4096</ferron_stream_buffer_kib>"))
            throw new AssertionError("Buffer size lost");
        if (!streaming.getXML().contains("<ferron_stream_commit>100000</ferron_stream_commit>"))
            throw new AssertionError("Stream commit interval lost");
        Files.write(file, configured.getBytes(UTF_8));
        TransMeta saved = new TransMeta(file.toString());
        TableOutputMeta loaded = (TableOutputMeta)saved.findStep("Valid rows").getStepMetaInterface();
        if (!loaded.getClass().getSimpleName().equals("FerronOutputMeta")
                || !"2".equals(loaded.getCommitSize()) || !"LABEL".equals(loaded.getFieldDatabase()[0]))
            throw new AssertionError("KTR mapping lost");
        if ((ferron || Boolean.getBoolean("test.platform")) && Boolean.getBoolean("test.ui")) {
            if (Boolean.getBoolean("test.platform")) {
                sql.execute("DELETE FROM ITEMS");
                sql.execute("INSERT INTO ITEMS VALUES(1,'a'), (2,'b'), (3,'c')");
            }
            loaded.setDatabaseMeta(null);
            dialog(saved, loaded);
            try (ResultSet check = sql.executeQuery("SELECT COUNT(*) FROM ITEMS")) {
                if (!check.next() || check.getInt(1) != 3) throw new AssertionError("Preview changed data");
            }
            Files.write(file, saved.getXML().getBytes(UTF_8));
            saved = new TransMeta(file.toString());
            loaded = (TableOutputMeta)saved.findStep("Valid rows").getStepMetaInterface();
            if (!loaded.getXML().contains("<ferron_adaptive_strategy>MEMORY</ferron_adaptive_strategy>"))
                throw new AssertionError("Lost adaptive setting");
            if (!loaded.getXML().contains("<ferron_length_validation><enabled>Y</enabled>")
                    || !loaded.getXML().contains("<target>LABEL</target>") || loaded.getXML().contains("<target>ID</target>"))
                throw new AssertionError("Length settings lost");
            if (!loaded.getXML().contains("<target_name>LABEL</target_name>"))
                throw new AssertionError("Missing snapshot after saving the dialog");
            if (!"Second".equals(loaded.getDatabaseMeta().getName()) ||
                    loaded.getXML().contains(URL) || loaded.getXML().contains("<password>"))
                throw new AssertionError("Expected a connection reference only");
        }
        if (!loaded.getXML().contains("<ferron_write_mode>" +
                ((ferron || Boolean.getBoolean("test.platform")) && Boolean.getBoolean("test.ui") ? "JDBC" : "AUTO") + "</ferron_write_mode>"))
            throw new AssertionError("Write mode lost");
        if (loaded.truncateTable() != (!ferron && !Boolean.getBoolean("test.platform") || Boolean.getBoolean("test.ui")))
            throw new AssertionError("Truncate flag lost");
        if (!Boolean.getBoolean("test.ui") && !Boolean.getBoolean("test.platform")) {
            String strategyXml = saved.getXML();
            verifyLengthFilter(sql, file, strategyXml);
            String legacy = strategyXml.replace("<ferron_adaptive_strategy>OFF</ferron_adaptive_strategy>", "");
            for (String flag : new String[]{"N","Y"}) {
                Files.write(file, legacy.replace("<ferron_adaptive_batches>N", "<ferron_adaptive_batches>" + flag)
                        .getBytes(UTF_8));
                String expectedStrategy = flag.equals("Y") ? "BALANCED" : "OFF";
                if (!new TransMeta(file.toString()).getXML().contains("<ferron_adaptive_strategy>" + expectedStrategy + "<"))
                    throw new AssertionError("Legacy strategy lost");
            }
            for (String strategy : new String[]{"OFF","MEMORY","LATENCY","BALANCED"}) {
                String tag = "<ferron_adaptive_strategy>" + strategy;
                Files.write(file, strategyXml.replace("<ferron_adaptive_strategy>OFF", tag).getBytes(UTF_8));
                TransMeta variant = new TransMeta(file.toString());
                if (!variant.getXML().contains(tag + "<")) throw new AssertionError("Strategy lost " + strategy);
                verifyRows(sql, variant, loaded.truncateTable());
            }
        } else {
            verifyRows(sql, saved, loaded.truncateTable());
        }
        System.out.println((ferron ? "Ferron" : "Native") + " CSV roundtrip passed");
    }

    private static void verifyLengthFilter(Statement sql, Path file, String xml) throws Exception {
        String enabled = xml.replaceFirst("(?s)<ferron_length_validation>.*?</ferron_length_validation>",
                "<ferron_length_validation><enabled>Y</enabled><target>LABEL</target></ferron_length_validation>");
        for (String mode : new String[]{"JDBC","BATCH"}) {
            Files.write(file, enabled.replace("<ferron_write_mode>AUTO", "<ferron_write_mode>" + mode).getBytes(UTF_8));
            TransMeta meta = new TransMeta(file.toString());
            TableOutputMeta output = (TableOutputMeta)meta.findStep("Valid rows").getStepMetaInterface();
            if (!output.getXML().contains("<target>LABEL</target>")) throw new AssertionError("Missing selected column");
            output.setTableName("NARROW_ITEMS");
            output.setTruncateTable(true);
            sql.execute("DROP TABLE IF EXISTS NARROW_ITEMS");
            sql.execute("CREATE TABLE NARROW_ITEMS(ID INTEGER PRIMARY KEY, LABEL VARCHAR(1))");
            sql.execute("INSERT INTO NARROW_ITEMS VALUES (99,'Z')");
            Trans run = new Trans(meta);
            run.setVariable("FERRON_OUTPUT_RANGE_COPY", "true");
            run.execute(null);
            run.waitUntilFinished();
            if (run.getErrors()!=0 || run.findRunThread("Valid rows").getLinesRejected()!=1
                    || run.findRunThread("Valid rows").getLinesOutput()!=2)
                throw new AssertionError("Unexpected length counters in " + mode);
            try (ResultSet rs = sql.executeQuery("SELECT ID,LABEL FROM NARROW_ITEMS ORDER BY ID")) {
                if (!rs.next() || rs.getInt(1)!=1 || !"A".equals(rs.getString(2))
                        || !rs.next() || rs.getInt(1)!=3 || !"C".equals(rs.getString(2)) || rs.next())
                    throw new AssertionError("Valid rows lost in " + mode);
            }

            TransMeta routed = verifyErrorHop(sql, file, meta, mode);
            Path csv = file.resolveSibling("customers.csv");
            byte[] original = Files.readAllBytes(csv);
            try {
                Files.write(csv, ("id,name,balance,active\n1,AA,1,true\n2,BB,2,true\n3,CC,3,true\n").getBytes(UTF_8));
                Trans rejected = new Trans(meta);
                rejected.execute(null);
                rejected.waitUntilFinished();
                if (rejected.getErrors()!=0 || rejected.findRunThread("Valid rows").getLinesRejected()!=3
                        || rejected.findRunThread("Valid rows").getLinesOutput()!=0)
                    throw new AssertionError("Expected three rejections in " + mode);
                Trans allRouted = new Trans(routed);
                allRouted.execute(null);
                allRouted.waitUntilFinished();
                if (allRouted.getErrors()!=0 || allRouted.findRunThread("Valid rows").getLinesRejected()!=3
                        || allRouted.findRunThread("Valid rows").getLinesOutput()!=0
                        || allRouted.findRunThread("Rejected rows").getLinesRead()!=3)
                    throw new AssertionError("Expected three routed rejections in " + mode);
                try (ResultSet rs = sql.executeQuery("SELECT COUNT(*), SUM(ID) FROM NARROW_ITEMS")) {
                    if (!rs.next() || rs.getInt(1)!=2 || rs.getInt(2)!=4)
                        throw new AssertionError("All-invalid input truncated destination");
                }
            } finally {
                Files.write(csv, original);
            }
        }
    }

    private static TransMeta verifyErrorHop(Statement sql, Path file, TransMeta original, String mode) throws Exception {
        // Reopen a saved transformation to exercise PDI's own error-handling XML.
        Files.write(file, original.getXML().getBytes(UTF_8));
        TransMeta meta = new TransMeta(file.toString());
        StepMeta writer = meta.findStep("Valid rows");
        StepMeta sink = new StepMeta("Dummy", "Rejected rows", new DummyTransMeta());
        meta.addStep(sink);
        meta.addTransHop(new TransHopMeta(writer, sink));
        StepErrorMeta errors = new StepErrorMeta(meta, writer, sink);
        errors.setNrErrorsValuename("error_count");
        errors.setErrorDescriptionsValuename("error_description");
        errors.setErrorFieldsValuename("error_column");
        errors.setErrorCodesValuename("error_code");
        errors.setEnabled(true);
        writer.setStepErrorMeta(errors);
        Files.write(file, meta.getXML().getBytes(UTF_8));
        TransMeta saved = new TransMeta(file.toString());
        if (!saved.findStep("Valid rows").isDoingErrorHandling()) throw new AssertionError("Lost error hop");

        Trans run = new Trans(saved);
        run.prepareExecution(null);
        java.util.List<Object[]> rejected = new java.util.ArrayList<>();
        java.util.List<RowMetaInterface> schemas = new java.util.ArrayList<>();
        run.findRunThread("Rejected rows").addRowListener(new RowAdapter() {
            @Override public void rowReadEvent(RowMetaInterface fields, Object[] row) {
                schemas.add(fields);
                rejected.add(row);
            }
        });
        run.startThreads();
        run.waitUntilFinished();
        if (run.getErrors()!=0 || run.findRunThread("Valid rows").getLinesRejected()!=1
                || run.findRunThread("Valid rows").getLinesOutput()!=2 || rejected.size()!=1)
            throw new AssertionError("Unexpected routed counts in " + mode + " received=" + rejected.size());
        RowMetaInterface fields = schemas.get(0);
        Object[] row = rejected.get(0);
        if (!"Lin, Ana".equals(fields.getString(row, "name", null))
                || fields.getInteger(row, "id", -1L)!=2L || fields.indexOfValue("balance")<0
                || fields.getInteger(row, "error_count", -1L)!=1L
                || !"LABEL".equals(fields.getString(row, "error_column", null))
                || !"FERRON_LENGTH_EXCEEDED".equals(fields.getString(row, "error_code", null))
                || !"Field length exceeded: limit=1 actual=8 unit=UTF16_UNITS".equals(fields.getString(row, "error_description", null)))
            throw new AssertionError("Incorrect rejected row in " + mode);
        try (ResultSet rs = sql.executeQuery("SELECT COUNT(*), SUM(ID) FROM NARROW_ITEMS")) {
            if (!rs.next() || rs.getInt(1)!=2 || rs.getInt(2)!=4) throw new AssertionError("Incorrect destination");
        }
        System.out.println("Native error handling passed " + mode);
        return saved;
    }

    private static void verifyRows(Statement sql, TransMeta saved, boolean truncate) throws Exception {
        sql.execute("DELETE FROM ITEMS");
        if (truncate) sql.execute("INSERT INTO ITEMS VALUES(1, 'old')");
        Trans t = new Trans(saved);
        t.execute(null);
        t.waitUntilFinished();
        if (t.getErrors() != 0) throw new AssertionError("Transformation failed");
        try (ResultSet rs = sql.executeQuery("SELECT ID,LABEL FROM ITEMS ORDER BY ID")) {
            for (int i = 1; i <= 3; i++)
                if (!rs.next() || rs.getInt(1) != i || (i == 2 && !"Lin, Ana".equals(rs.getString(2))))
                    throw new AssertionError("Incorrect data");
            if (rs.next()) throw new AssertionError("Extra row");
        }
    }

    private static org.eclipse.swt.widgets.Button button(org.eclipse.swt.widgets.Composite parent, String label) {
        for (org.eclipse.swt.widgets.Control child : parent.getChildren()) {
            if (child instanceof org.eclipse.swt.widgets.Button &&
                    label.equals(((org.eclipse.swt.widgets.Button)child).getText()))
                return (org.eclipse.swt.widgets.Button)child;
            if (child instanceof org.eclipse.swt.widgets.Composite) {
                org.eclipse.swt.widgets.Button b = button((org.eclipse.swt.widgets.Composite)child, label);
                if (b != null) return b;
            }
        }
        return null;
    }

    private static org.eclipse.swt.custom.CCombo picker(Composite parent) {
        for (Control child : parent.getChildren()) {
            if (child instanceof org.eclipse.swt.custom.CCombo) return (org.eclipse.swt.custom.CCombo)child;
            if (child instanceof Composite && !(child instanceof Table)) {
                org.eclipse.swt.custom.CCombo found = picker((Composite)child);
                if (found != null) return found;
            }
        }
        if (parent instanceof Shell) throw new AssertionError("Native connection selector missing");
        return null;
    }

    private static Shell outputWindow(Shell parent) {
        for (Shell window : parent.getShells())
            if ("Ferron Database Output".equals(window.getText())) return window;
        throw new AssertionError("Output dialog missing");
    }

    private static void dialog(TransMeta trans, TableOutputMeta input) throws Exception {
        org.eclipse.swt.widgets.Display display = new org.eclipse.swt.widgets.Display();
        org.pentaho.di.ui.core.PropsUI.init(display, org.pentaho.di.core.Props.TYPE_PROPERTIES_SPOON);
        org.eclipse.swt.widgets.Shell parent = new org.eclipse.swt.widgets.Shell(display);
        display.addFilter(SWT.Show, event -> {
            if (event.widget instanceof Shell) ((Shell)event.widget).setLocation(-20000, -20000);
        });
        PluginRegistry registry = PluginRegistry.getInstance();
        PluginInterface plugin = registry.getPlugin(StepPluginType.class, input);
        Class<?> type = (Class<?>)registry.getClass(plugin, input.getDialogClassName());
        DatabaseMeta second = (DatabaseMeta)trans.findDatabase("Local").clone();
        second.setName("Second");
        for (int i = 0; i < 3; i++) {
            final int pass = i;
            if (pass == 1) trans.addDatabase(second);
            if (pass == 2) input.setDatabaseMeta(trans.findDatabase("Local"));
            TableOutputMeta nativeMeta = new TableOutputMeta();
            nativeMeta.setDefault();
            nativeMeta.setDatabaseMeta(input.getDatabaseMeta());
            org.pentaho.di.ui.trans.steps.tableoutput.TableOutputDialog nativeDialog =
                    new org.pentaho.di.ui.trans.steps.tableoutput.TableOutputDialog(parent, nativeMeta, trans, "Valid rows");
            java.util.List<String> expected = new java.util.ArrayList<>();
            display.asyncExec(() -> {
                for (Shell window : parent.getShells()) {
                    if (!window.isVisible() || window.getChildren().length == 0) continue;
                    org.eclipse.swt.custom.CCombo nativePicker = picker(window);
                    expected.add(nativePicker.getText());
                    expected.addAll(java.util.Arrays.asList(nativePicker.getItems()));
                    window.close();
                    return;
                }
                throw new AssertionError("Table Output dialog missing");
            });
            nativeDialog.open();
            StepDialogInterface preview = (StepDialogInterface)type
                    .getConstructor(Shell.class, Object.class, TransMeta.class, String.class)
                    .newInstance(parent, input, trans, "Valid rows");
            display.asyncExec(() -> {
                Shell window = outputWindow(parent);
                org.eclipse.swt.custom.CCombo picker = picker(window);
                if (!expected.get(0).equals(picker.getText()) ||
                        !expected.subList(1, expected.size()).equals(java.util.Arrays.asList(picker.getItems())))
                    throw new AssertionError("Connection list differs from Table Output");
                if (picker.getItemCount() != (pass == 0 ? 1 : 2) ||
                        !(pass == 1 ? "" : "Local").equals(picker.getText()))
                    throw new AssertionError("Unexpected selection " + pass + ": " + picker.getText());
                button(window, "Cancel").notifyListeners(SWT.Selection, null);
            });
            preview.open();
            if (pass < 2 && input.getDatabaseMeta() != null) throw new AssertionError("Cancel changed connection");
        }
        StepDialogInterface dialog = (StepDialogInterface)type
                .getConstructor(Shell.class, Object.class, TransMeta.class, String.class)
                .newInstance(parent, input, trans, "Valid rows");
        display.timerExec(10000, parent::dispose);
        display.asyncExec(() -> {
            Shell shell = outputWindow(parent);
            org.eclipse.swt.custom.CCombo selector = picker(shell);
            selector.select(selector.indexOf("Second"));
            button(shell, "Test").notifyListeners(SWT.Selection, null);
            boolean connected = false;
            for (Control child : shell.getChildren())
                if (child instanceof Label && "Connection successful.".equals(((Label)child).getText())) connected = true;
            if (!connected) throw new AssertionError("Connection test failed");
            button(shell, "Browse").notifyListeners(SWT.Selection, null);
            button(shell, "Tables").notifyListeners(SWT.Selection, null);
            boolean schemaFound = false, tableFound = false;
            for (Control c : shell.getChildren()) if (c instanceof Combo) {
                Combo box = (Combo)c;
                box.setListVisible(false);
                schemaFound |= box.indexOf("PUBLIC") >= 0;
                tableFound |= box.indexOf("ITEMS") >= 0;
            }
            if (!schemaFound || !tableFound)
                throw new AssertionError("Browse schema=" + schemaFound + " table=" + tableFound);
            for (Control c : shell.getChildren()) if (c instanceof Combo) {
                Combo combo = (Combo)c;
                if (combo.indexOf("2048") >= 0) combo.setText("2048");
                if (combo.indexOf("JDBC") >= 0) combo.setText("JDBC");
            }
            Combo adaptive = null;
            for (Control child : shell.getChildren()) if (child instanceof Combo &&
                    ((Combo) child).indexOf("BALANCED") >= 0) adaptive = (Combo)child;
            if (adaptive == null || !adaptive.getText().equals("OFF") || adaptive.indexOf("LATENCY") < 0
                    || adaptive.indexOf("MEMORY") < 0) throw new AssertionError("Unexpected adaptive options");
            if (adaptive.isEnabled()) throw new AssertionError("JDBC must disable adaptive batches");
            if (button(shell, "Binary COPY").getSelection() || button(shell, "Double buffer").getSelection())
                throw new AssertionError("Stream options should default to off");
            Button truncate = button(shell, "Truncate table");
            if (truncate.getSelection()) throw new AssertionError("Unexpected truncate");
            truncate.setSelection(true);
            for (Control child : shell.getChildren()) if (child instanceof Combo) {
                Combo choice = (Combo)child;
                if (choice.indexOf("JDBC") < 0) continue;
                for (String requested : new String[]{"AUTO","JDBC"}) {
                    choice.setText(requested);
                    if (adaptive.isEnabled() != requested.equals("AUTO"))
                        throw new AssertionError("Adaptive selector state for " + requested);
                    if (adaptive.isEnabled()) adaptive.setText("MEMORY");
                    button(shell,"Check mode").notifyListeners(SWT.Selection,null);
                    String expectedMode = requested.equals("AUTO") ? "BATCH" : "JDBC";
                    boolean found = false;
                    for (Control label : shell.getChildren())
                        if (label instanceof Label && ((Label)label).getText().startsWith(
                                "Mode preview: " + requested + " -> " + expectedMode + " ")) found = true;
                    if (!found) throw new AssertionError("Incorrect mode preview " + requested);
                }
            }
            button(shell, "Get fields").notifyListeners(SWT.Selection, null);
            button(shell, "Get fields").notifyListeners(SWT.Selection, null);
            for (Control c : shell.getChildren()) if (c instanceof Table) {
                Table grid = (Table)c;
                if (grid.getItemCount() != 2 || !"ID".equals(grid.getItem(0).getText()))
                    throw new AssertionError("Field lookup failed");
                if (grid.getColumnCount()!=5 || !grid.getColumn(4).getText().equals("Validate")
                        || !grid.getItem(0).getText(3).isEmpty() || grid.getItem(1).getText(2).isEmpty()
                        || !"100".equals(grid.getItem(1).getText(3))) throw new AssertionError("Column metadata");
                java.util.List<Button> checks = new java.util.ArrayList<>();
                java.util.List<org.eclipse.swt.custom.CCombo> inputs = new java.util.ArrayList<>();
                for (Control child : grid.getChildren()) {
                    if (child instanceof Button) checks.add((Button)child);
                    if (child instanceof org.eclipse.swt.custom.CCombo) inputs.add((org.eclipse.swt.custom.CCombo)child);
                }
                Button master = button(shell,"Enable field length validation");
                if (master.getSelection() || checks.get(1).isEnabled()) throw new AssertionError("Unexpected default");
                master.setSelection(true);
                master.notifyListeners(SWT.Selection,null);
                inputs.get(1).setText("name");
                if (checks.get(0).isEnabled() || !checks.get(1).isEnabled()) throw new AssertionError("Wrong eligibility");
                checks.get(1).setSelection(true);
                inputs.get(1).setText("");
                if (checks.get(1).isEnabled()) throw new AssertionError("Unmapped column enabled");
                inputs.get(1).setText("name");
                button(shell, "Refresh metadata").notifyListeners(SWT.Selection, null);
                if (!checks.get(1).getSelection() || !"name".equals(inputs.get(1).getText()))
                    throw new AssertionError("Refresh reset choices");
            }
            button(shell, "Refresh metadata").notifyListeners(SWT.Selection, null);
            button(shell, "OK").notifyListeners(SWT.Selection, null);
        });
        if (!"Valid rows".equals(dialog.open()) ||
                !input.getXML().contains("<ferron_stream_buffer_kib>2048</ferron_stream_buffer_kib>") || !"name".equals(input.getFieldStream()[1]))
            throw new AssertionError("Dialog mapping failed");
        String beforeCancel = input.getXML();
        StepDialogInterface reopened = (StepDialogInterface)type
                .getConstructor(Shell.class, Object.class, TransMeta.class, String.class)
                .newInstance(parent, input, trans, "Valid rows");
        display.asyncExec(() -> {
            Shell window = outputWindow(parent);
            Button master = button(window, "Enable field length validation");
            if (!master.getSelection()) throw new AssertionError("Lost global setting");
            int selected = 0;
            for (Control control : window.getChildren()) if (control instanceof Table) {
                Table grid = (Table)control;
                if (!"100".equals(grid.getItem(1).getText(3))) throw new AssertionError("Cached length missing");
                for (Control child : grid.getChildren())
                    if (child instanceof Button && ((Button)child).getSelection() && child.isEnabled()) selected++;
            }
            if (selected != 1) throw new AssertionError("Wrong saved checkboxes");
            master.setSelection(false);
            master.notifyListeners(SWT.Selection, null);
            button(window, "Cancel").notifyListeners(SWT.Selection, null);
        });
        reopened.open();
        if (!beforeCancel.equals(input.getXML())) throw new AssertionError("Cancel changed settings");
        parent.dispose();
        display.dispose();
        System.out.println("SWT dialog passed");
    }

    public static void main(String[] args) {
        try {
            KettleEnvironment.init();
            try (Connection c = DriverManager.getConnection(URL, "sa", ""); Statement s = c.createStatement()) {
                s.execute("CREATE TABLE ITEMS(ID INTEGER PRIMARY KEY, LABEL VARCHAR(100))");
                OutputTypeParityTest.run(s, URL);
                run(Paths.get(args[0]), false, s);
                if (!Boolean.getBoolean("test.platform")) run(Paths.get(args[0]), true, s);
            }
            System.exit(0);
        } catch (Throwable e) {
            e.printStackTrace();
            System.exit(1);
        }
    }
}
