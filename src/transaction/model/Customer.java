package transaction.model;

import transaction.Reservation;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * One row of CUSTOMERS, together with the customer's reservations.
 */
public class Customer implements Serializable {

    private static final long serialVersionUID = 1L;

    private final String name;
    private final List<Reservation> reservations = new ArrayList<>();
    private boolean deleted;

    public Customer(String name) {
        this.name = name;
    }

    public Customer copy() {
        Customer copy = new Customer(name);
        copy.reservations.addAll(reservations);
        copy.deleted = deleted;
        return copy;
    }

    public String getName() {
        return name;
    }

    public boolean isDeleted() {
        return deleted;
    }

    public void markDeleted() {
        this.deleted = true;
    }

    public boolean hasReservation(int resvType, String resvKey) {
        for (Reservation reservation : reservations) {
            if (reservation.getResvType() == resvType && reservation.getResvKey().equals(resvKey)) {
                return true;
            }
        }
        return false;
    }

    public void addReservation(Reservation reservation) {
        reservations.add(reservation);
    }

    public List<Reservation> getReservations() {
        return new ArrayList<>(reservations);
    }

    public int totalBill() {
        int sum = 0;
        for (Reservation reservation : reservations) {
            sum += reservation.getPrice();
        }
        return sum;
    }
}