package transaction.model;

import java.io.Serializable;

/**
 * One row of a countable resource table (FLIGHTS, HOTELS or CARS).
 */
public class StockItem implements Serializable {

    private static final long serialVersionUID = 1L;

    private final String key;
    private int price;
    private int total;
    private int available;
    private boolean deleted;

    public StockItem(String key) {
        this.key = key;
    }

    public StockItem copy() {
        StockItem copy = new StockItem(key);
        copy.price = price;
        copy.total = total;
        copy.available = available;
        copy.deleted = deleted;
        return copy;
    }

    public String getKey() {
        return key;
    }

    public int getPrice() {
        return price;
    }

    public void setPrice(int price) {
        this.price = price;
    }

    public int getTotal() {
        return total;
    }

    public void setTotal(int total) {
        this.total = total;
    }

    public int getAvailable() {
        return available;
    }

    public void setAvailable(int available) {
        this.available = available;
    }

    public boolean isDeleted() {
        return deleted;
    }

    public void markDeleted() {
        this.deleted = true;
    }
}