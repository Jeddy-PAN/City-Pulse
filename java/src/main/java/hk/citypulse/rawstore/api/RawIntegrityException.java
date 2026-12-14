package hk.citypulse.rawstore.api;

/** 读出的字节与登记的 sha256 不一致，或对象缺失（D03 §10）。 */
public class RawIntegrityException extends RuntimeException {

    public RawIntegrityException(String message) {
        super(message);
    }
}
