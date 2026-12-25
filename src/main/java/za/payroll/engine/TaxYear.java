package za.payroll.engine;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * Everything that changes when a new tax year starts. A new year is a new entry
 * here, and old pay runs keep using the tables of their own year.
 *
 * <p>Amounts are in rand, as SARS publishes them:
 * https://www.sars.gov.za/tax-rates/income-tax/rates-of-tax-for-individuals/
 */
public record TaxYear(
    int year,
    List<Bracket> brackets,
    int primaryRebate, int secondaryRebate, int tertiaryRebate,
    int medicalFirstTwo, int medicalOthers,
    int retirementCap,
    int uifMonthlyCeiling,
    BigDecimal minimumWage) {

  /** Tax is {@code base} plus {@code percent} of whatever is above {@code above}. */
  public record Bracket(long above, long base, int percent) {}

  private static final List<TaxYear> KNOWN = List.of(
      new TaxYear(2026,
          List.of(new Bracket(0, 0, 18), new Bracket(237_100, 42_678, 26), new Bracket(370_500, 77_362, 31), new Bracket(512_800, 121_475, 36),
              new Bracket(673_000, 179_147, 39), new Bracket(857_900, 251_258, 41), new Bracket(1_817_000, 644_489, 45)),
          17_235, 9_444, 3_145, 364, 246, 350_000, 17_712, new BigDecimal("28.79")),
      new TaxYear(2027,
          List.of(new Bracket(0, 0, 18), new Bracket(245_100, 44_118, 26), new Bracket(383_100, 79_998, 31), new Bracket(530_200, 125_599, 36),
              new Bracket(695_800, 185_215, 39), new Bracket(887_000, 259_783, 41), new Bracket(1_878_600, 666_339, 45)),
          17_820, 9_765, 3_249, 376, 254, 430_000, 17_712, new BigDecimal("30.23")));

  /** The tax year named 2027 runs from 1 March 2026 to the end of February 2027. */
  public static int yearOf(LocalDate date) {
    return date.getMonthValue() >= 3 ? date.getYear() + 1 : date.getYear();
  }

  /** Never guesses: paying people with last year's tables would quietly be wrong. */
  public static TaxYear of(LocalDate date) {
    return KNOWN.stream().filter(t -> t.year == yearOf(date)).findFirst()
        .orElseThrow(() -> new IllegalArgumentException("There are no tax tables for " + date + " yet. Add them to TaxYear first."));
  }

  public static LocalDate lastKnownDay() {
    return LocalDate.of(KNOWN.getLast().year, 3, 1).minusDays(1);
  }

  public LocalDate start() {
    return LocalDate.of(year - 1, 3, 1);
  }

  /** What someone's age earns them is decided by how old they'll be on the last day of the tax year. */
  public int ageAtEnd(LocalDate born) {
    return born.until(LocalDate.of(year, 3, 1).minusDays(1)).getYears();
  }
}
