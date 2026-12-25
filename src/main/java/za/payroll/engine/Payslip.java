package za.payroll.engine;

import java.util.List;

public record Payslip(
    List<Line> earnings,
    List<Line> deductions,
    long gross, long bonus, long retirement, long medicalCredit,
    long paye, long uif, long net,
    long employerUif, long employerSdl, long cost) {

  /** {@code why} says how the amount was reached, in words the employee can check. */
  public record Line(String label, long cents, String why) {}
}
