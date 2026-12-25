package za.payroll.engine;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** All that one payslip depends on. The same input always gives the same payslip. */
public record PayInput(
    LocalDate month,
    LocalDate born,
    long monthlySalary,
    BigDecimal hoursPerWeek,
    /** Share of the month worked, for people who joined or left part-way. */
    int daysWorked, int daysInMonth,
    BigDecimal retirementPercent,
    /** People on the medical scheme, the employee included. */
    int medicalMembers,
    List<Extra> extras,
    YearToDate before) {

  public enum Kind { OVERTIME, SUNDAY, UNPAID_LEAVE, BONUS, REPAYMENT, DEDUCTION }

  /** {@code quantity} is hours or days, {@code cents} is money. Each kind uses one of them. */
  public record Extra(Kind kind, BigDecimal quantity, long cents, String note) {}

  /** What earlier payslips in this tax year already add up to. */
  public record YearToDate(int months, long gross, long bonus, long retirement, long medicalCredit, long paye) {
    public static final YearToDate NONE = new YearToDate(0, 0, 0, 0, 0, 0);
  }
}
