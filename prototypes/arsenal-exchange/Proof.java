import exchange.core.*;
import java.util.UUID;
import java.nio.file.*;
import static exchange.core.Shipment.Outcome.*;
import static exchange.core.Shipment.Depot.*;
public class Proof {
 static void check(boolean value){ if(!value) throw new AssertionError(); }
 public static void main(String[] args) throws Exception {
   UUID a=new UUID(0,1),b=new UUID(0,2);
   Path state=Path.of(args[0]),dir=Path.of(args[1]);
   try (Exchange ledger=Exchange.open(state)){
    String job=args[2];
    boolean bell=false;
    switch(job){
     case "reserve" -> {
      check(ledger.poll(dir).current() && ledger.bulletin().revision()==42);
      check(ledger.claim(a,WEST,9,20)==INVALID_QUANTITY);
      check(ledger.claim(a,WEST,3,21)==CLAIMED);
      check(ledger.claim(b,EAST,5,21)==CLAIMED);
      check(ledger.claim(new UUID(0,3),WEST,3,22)==UNAVAILABLE);
      check(ledger.unload(a,22)==BYPASS_REQUIRED);
      check(ledger.passBypass(a,23)==BYPASS_RECORDED);
      check(ledger.passBypass(b,23)==BYPASS_RECORDED);
     }
     case "unload-offline" -> {
      check(ledger.unload(a,24)==UNLOADED);
      check(ledger.unload(a,25)==NO_CLAIM);
      check(ledger.unload(b,26)==COMPLETED && ledger.pending());
      check(!ledger.poll(dir).current() && ledger.pending());
      check(ledger.unload(b,27)==NO_CLAIM);
     }
     case "solo" -> {
      check(ledger.poll(dir).current() && ledger.bulletin().revision()==42);
      check(ledger.claim(a,WEST,8,10)==CLAIMED);
      check(ledger.passBypass(a,11)==BYPASS_RECORDED);
      check(ledger.unload(a,12)==COMPLETED && ledger.pending());
     }
     default -> {
      var result=ledger.poll(dir);
      bell=result.arrivalAnnounced();
      check(bell==job.equals("arrival"));
      check(result.current()==!job.startsWith("reject"));
      check(ledger.bulletin().revision()==Integer.parseInt(args[3]));
     }
    }
    var bulletin=ledger.bulletin();
    System.out.printf("%s rev=%03d gate=%s index=%d qty=%d pending=%s bell=%s id=%s%n",job,bulletin.revision(),bulletin.gate(),bulletin.index(),ledger.shipment().deliveredQuantity(),ledger.pending(),bell,bulletin.arrivalId());
   }
 }
}
