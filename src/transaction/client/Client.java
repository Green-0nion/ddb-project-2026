package transaction.client;

import transaction.WorkflowController;
import transaction.util.Config;
import transaction.util.RmiUtil;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Small command-line client for the reservation system.
 *
 * <pre>
 *   java -cp out/classes transaction.client.Client          # demo
 *   java -cp out/classes transaction.client.Client shell    # interactive
 * </pre>
 *
 * The interactive shell uses one command per line; run {@code help} for the
 * list. Customer and resource names must not contain spaces.
 */
public final class Client {

    private final WorkflowController wc;

    private Client(WorkflowController wc) {
        this.wc = wc;
    }

    public static void main(String[] args) throws Exception {
        WorkflowController wc = lookup();
        Client client = new Client(wc);
        if (args.length > 0 && "shell".equals(args[0])) {
            client.shell();
        } else {
            client.demo();
        }
    }

    private static WorkflowController lookup() throws Exception {
        WorkflowController wc = RmiUtil.lookup(WorkflowController.RMIName,
                Config.port("wc.port"), WorkflowController.class);
        System.out.println(wc.reconnect() ? "connected" : "connected, but reconnect() reported a problem");
        return wc;
    }

    // ------------------------------------------------------------------
    // Demo
    // ------------------------------------------------------------------

    private void demo() throws Exception {
        int t1 = wc.start();
        say("addFlight", wc.addFlight(t1, "CA1001", 5, 800));
        say("newCustomer", wc.newCustomer(t1, "alice"));
        say("reserveFlight", wc.reserveFlight(t1, "alice", "CA1001"));
        System.out.println("seats left in t1: " + wc.queryFlight(t1, "CA1001"));
        wc.commit(t1);
        System.out.println("t1 committed");

        int t2 = wc.start();
        System.out.println("seats left after commit: " + wc.queryFlight(t2, "CA1001"));
        System.out.println("alice's bill: " + wc.queryCustomerBill(t2, "alice"));
        wc.commit(t2);

        int t3 = wc.start();
        say("deleteCustomer", wc.deleteCustomer(t3, "alice"));
        wc.commit(t3);

        int t4 = wc.start();
        System.out.println("seats after deleting alice: " + wc.queryFlight(t4, "CA1001"));
        wc.commit(t4);
    }

    // ------------------------------------------------------------------
    // Interactive shell
    // ------------------------------------------------------------------

    private void shell() throws Exception {
        System.out.println("type 'help' for commands, 'exit' to quit");
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
        String line;
        while ((line = in.readLine()) != null) {
            line = line.trim();
            if (line.isEmpty()) {
                continue;
            }
            if ("exit".equals(line) || "quit".equals(line)) {
                return;
            }
            try {
                execute(line.split("\\s+"));
            } catch (Exception e) {
                System.out.println("error: " + e.getMessage());
            }
        }
    }

    private void execute(String[] parts) throws Exception {
        String command = parts[0].toLowerCase();
        switch (command) {
            case "help":
                printHelp();
                return;
            case "start":
                System.out.println("xid = " + wc.start());
                return;
            case "commit":
                System.out.println(wc.commit(xid(parts[1])));
                return;
            case "abort":
                wc.abort(xid(parts[1]));
                System.out.println("aborted");
                return;
            case "addflight":
                say(command, wc.addFlight(xid(parts[1]), parts[2], integer(parts[3]), integer(parts[4])));
                return;
            case "delflight":
                say(command, wc.deleteFlight(xid(parts[1]), parts[2]));
                return;
            case "addrooms":
                say(command, wc.addRooms(xid(parts[1]), parts[2], integer(parts[3]), integer(parts[4])));
                return;
            case "delrooms":
                say(command, wc.deleteRooms(xid(parts[1]), parts[2], integer(parts[3])));
                return;
            case "addcars":
                say(command, wc.addCars(xid(parts[1]), parts[2], integer(parts[3]), integer(parts[4])));
                return;
            case "delcars":
                say(command, wc.deleteCars(xid(parts[1]), parts[2], integer(parts[3])));
                return;
            case "newcustomer":
                say(command, wc.newCustomer(xid(parts[1]), parts[2]));
                return;
            case "delcustomer":
                say(command, wc.deleteCustomer(xid(parts[1]), parts[2]));
                return;
            case "queryflight":
                System.out.println(wc.queryFlight(xid(parts[1]), parts[2]));
                return;
            case "flightprice":
                System.out.println(wc.queryFlightPrice(xid(parts[1]), parts[2]));
                return;
            case "queryrooms":
                System.out.println(wc.queryRooms(xid(parts[1]), parts[2]));
                return;
            case "roomsprice":
                System.out.println(wc.queryRoomsPrice(xid(parts[1]), parts[2]));
                return;
            case "querycars":
                System.out.println(wc.queryCars(xid(parts[1]), parts[2]));
                return;
            case "carsprice":
                System.out.println(wc.queryCarsPrice(xid(parts[1]), parts[2]));
                return;
            case "bill":
                System.out.println(wc.queryCustomerBill(xid(parts[1]), parts[2]));
                return;
            case "reserveflight":
                say(command, wc.reserveFlight(xid(parts[1]), parts[2], parts[3]));
                return;
            case "reserveroom":
                say(command, wc.reserveRoom(xid(parts[1]), parts[2], parts[3]));
                return;
            case "reservecar":
                say(command, wc.reserveCar(xid(parts[1]), parts[2], parts[3]));
                return;
            case "itinerary":
                itinerary(parts);
                return;
            case "reconnect":
                System.out.println(wc.reconnect());
                return;
            case "die":
                wc.dieNow(parts[1]);
                return;
            default:
                System.out.println("unknown command: " + command);
        }
    }

    /** itinerary <xid> <customer> <location> <needCar> <needRoom> <flight1,flight2,...> */
    private void itinerary(String[] parts) throws Exception {
        List<String> flights = new ArrayList<>(Arrays.asList(parts[6].split(",")));
        boolean ok = wc.reserveItinerary(xid(parts[1]), parts[2], flights, parts[3],
                Boolean.parseBoolean(parts[4]), Boolean.parseBoolean(parts[5]));
        say("itinerary", ok);
    }

    private static int xid(String text) {
        return Integer.parseInt(text);
    }

    private static int integer(String text) {
        return Integer.parseInt(text);
    }

    private static void say(String operation, boolean result) {
        System.out.println(operation + ": " + result);
    }

    private static void printHelp() {
        System.out.println("  start");
        System.out.println("  commit <xid>   abort <xid>");
        System.out.println("  addflight <xid> <flight> <seats> <price>");
        System.out.println("  delflight <xid> <flight>");
        System.out.println("  addrooms  <xid> <location> <num> <price>");
        System.out.println("  delrooms  <xid> <location> <num>");
        System.out.println("  addcars   <xid> <location> <num> <price>");
        System.out.println("  delcars   <xid> <location> <num>");
        System.out.println("  newcustomer <xid> <name>   delcustomer <xid> <name>");
        System.out.println("  queryflight|flightprice|queryrooms|roomsprice|querycars|carsprice <xid> <key>");
        System.out.println("  bill <xid> <customer>");
        System.out.println("  reserveflight <xid> <customer> <flight>");
        System.out.println("  reserveroom <xid> <customer> <location>");
        System.out.println("  reservecar  <xid> <customer> <location>");
        System.out.println("  itinerary <xid> <customer> <location> <needCar> <needRoom> <f1,f2,...>");
        System.out.println("  reconnect     die <TM|RMFlights|RMRooms|RMCars|RMCustomers|WC|ALL>");
        System.out.println("  exit");
    }
}