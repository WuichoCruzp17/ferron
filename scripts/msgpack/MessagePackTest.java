import ferron.MessagePackClient;
import java.nio.file.Paths;

public class MessagePackTest {
    public static void main(String[] args) throws Exception {
        for (boolean prefetch : new boolean[] {false, true}) {
            ContractTest.Client client = (csv, config, dispatcher) ->
                new MessagePackClient().execute(Paths.get(args[1]), csv, config, dispatcher, prefetch);
            ContractTest.verifyCases(client);
            ContractTest.verifyEquivalence(Paths.get(args[0]), client);
            System.out.println("MessagePack contract passed prefetch=" + prefetch);
        }
    }
}
