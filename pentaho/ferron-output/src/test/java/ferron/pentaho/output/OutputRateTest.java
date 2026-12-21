package ferron.pentaho.output;

import ferron.database.core.*;
import ferron.database.jdbc.JdbcBatchWriter;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import org.pentaho.di.core.exception.KettleException;

public final class OutputRateTest {
    private static void check(boolean ok) { if (!ok) throw new AssertionError(); }

    public static void main(String[] args) throws Exception {
        List<Object[]> sample = Collections.singletonList(new Object[]{"\u00e9",null,new byte[3],12});
        check(OutputRate.payload(sample)==7);
        check(OutputRate.duration(1,3)==333333334L);
        new OutputRate("",null).await(sample,()->true);
        for(String bad : Arrays.asList("-1","1.2","bad")) {
            try { new OutputRate("0",bad); throw new AssertionError(); }
            catch(KettleException expected) { }
        }
        try { new OutputRate("1","0").await(sample,()->true); throw new AssertionError(); }
        catch(KettleException expected) { }
        Class.forName("org.h2.Driver");
        String url="jdbc:h2:mem:rates";
        try(Connection db=DriverManager.getConnection(url); Statement s=db.createStatement()) {
            s.execute("CREATE TABLE T (TXT VARCHAR(16))");
            ExecutorService pool=Executors.newFixedThreadPool(3);
            CyclicBarrier barrier=new CyclicBarrier(3);
            try {
                List<Future<Long>> times=new ArrayList<>();
                for(String[] limits:new String[][]{{"1000","0"},{"0","8000"},{"2000","8000"}})
                    times.add(pool.submit(()->write(url,limits,barrier)));
                for(Future<Long> time:times) {
                    long ms=time.get(15,TimeUnit.SECONDS);
                    check(ms>=1000);
                    System.out.println("OutputRate 1000 rows in "+ms+" ms");
                }
                try(ResultSet r=s.executeQuery("SELECT COUNT(*) FROM T")) {
                    check(r.next() && r.getInt(1)==3000);
                }
            } finally { pool.shutdownNow(); }
        }
        System.out.println("Concurrent rate limits passed");
    }

    static long write(String url,String[] limits,CyclicBarrier barrier) throws Exception {
        try(Connection db=DriverManager.getConnection(url)) {
            WritePlan plan=new WritePlan(null,"T",Collections.singletonList(new WritePlan.Column(0,"TXT")),
                    WritePlan.Transaction.WRITER_MANAGED);
            JdbcBatchWriter writer=new JdbcBatchWriter(db,100,Types.VARCHAR);
            List<Object[]> batch=Collections.nCopies(100,new Object[]{"12345678"});
            barrier.await(5,TimeUnit.SECONDS);
            long start=System.nanoTime();
            OutputRate rate=new OutputRate(limits[0],limits[1]);
            for(int i=0;i<10;i++) {
                rate.await(batch,()->false);
                check(writer.write(plan,batch,()->false).committed==100);
            }
            return (System.nanoTime()-start)/1000000;
        }
    }
}
