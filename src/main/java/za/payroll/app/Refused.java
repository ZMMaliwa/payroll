package za.payroll.app;

import org.springframework.http.HttpStatus;

/** A request we understood and refuse. The message is safe to show. */
public class Refused extends RuntimeException {
  final HttpStatus status;
  public Refused(HttpStatus status, String message) {
    super(message);
    this.status = status;
  }
  static Refused missing(String what) { return new Refused(HttpStatus.NOT_FOUND, "That " + what + " doesn't exist."); }
  static Refused conflict(String message) { return new Refused(HttpStatus.CONFLICT, message); }
}
