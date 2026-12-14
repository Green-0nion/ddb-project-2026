package transaction;

import java.io.Serializable;

/**
 * A reservation row: which customer reserved what, and at which price.
 */
public class Reservation implements ResourceItem, Serializable {

    private static final long serialVersionUID = 1L;

    public static final String INDEX_CUSTNAME = "custName";

    public static final int RESERVATION_TYPE_FLIGHT = 1;
    public static final int RESERVATION_TYPE_HOTEL = 2;
    public static final int RESERVATION_TYPE_CAR = 3;

    protected String custName;
    protected int resvType;
    protected String resvKey;
    protected int price;
    protected boolean isdeleted = false;

    public Reservation(String custName, int resvType, String resvKey) {
        this(custName, resvType, resvKey, 0);
    }

    public Reservation(String custName, int resvType, String resvKey, int price) {
        this.custName = custName;
        this.resvType = resvType;
        this.resvKey = resvKey;
        this.price = price;
    }

    public String[] getColumnNames() {
        return new String[]{"custName", "resvType", "resvKey", "price"};
    }

    public String[] getColumnValues() {
        return new String[]{custName, String.valueOf(resvType), resvKey, String.valueOf(price)};
    }

    public Object getIndex(String indexName) throws InvalidIndexException {
        if (INDEX_CUSTNAME.equals(indexName)) {
            return custName;
        }
        throw new InvalidIndexException(indexName);
    }

    public Object getKey() {
        return new ReservationKey(custName, resvType, resvKey);
    }

    public String getCustName() {
        return custName;
    }

    public String getResvKey() {
        return resvKey;
    }

    public int getResvType() {
        return resvType;
    }

    public int getPrice() {
        return price;
    }

    public boolean isDeleted() {
        return isdeleted;
    }

    public void delete() {
        isdeleted = true;
    }

    public Object clone() {
        Reservation copy = new Reservation(custName, resvType, resvKey, price);
        copy.isdeleted = isdeleted;
        return copy;
    }
}