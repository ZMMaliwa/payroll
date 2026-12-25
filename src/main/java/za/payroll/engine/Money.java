package za.payroll.engine;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Money is a whole number of cents. Fractions only exist inside a sum, and are rounded once, here. */
public final class Money {
  private Money() {}

  public static long rand(long rand) {
    return Math.multiplyExact(rand, 100L);
  }

  public static long round(BigDecimal cents) {
    return cents.setScale(0, RoundingMode.HALF_UP).longValueExact();
  }

  /** amount × top ÷ bottom, rounded once. */
  public static long share(long amount, long top, long bottom) {
    return BigDecimal.valueOf(amount).multiply(BigDecimal.valueOf(top)).divide(BigDecimal.valueOf(bottom), 0, RoundingMode.HALF_UP).longValueExact();
  }

  public static long times(long amount, BigDecimal by) {
    return round(BigDecimal.valueOf(amount).multiply(by));
  }

  /** 1234567 cents as "R12 345.67". */
  public static String show(long cents) {
    long whole = Math.abs(cents);
    String rand = Long.toString(whole / 100).replaceAll("(?<=\\d)(?=(\\d{3})+$)", " ");
    return (cents < 0 ? "-R" : "R") + rand + String.format(".%02d", whole % 100);
  }
}
