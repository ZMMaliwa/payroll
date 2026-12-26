# Payroll

**Live demo:** https://payroll-t1hn.onrender.com (the first visit can take a minute while the free server wakes)

A South African payroll system in Java. It works out PAYE, UIF and the skills levy, explains every amount in plain words, and won't pay anyone until a second person has approved the run.

The people and money are made up. **Don't use it to pay anyone.**

## What it does

- Works out pay with overtime, Sunday work, unpaid leave, bonuses, repaid expenses and deductions, and part months for people who join or leave.
- Shows how each figure was reached, on screen and on the PDF payslip.
- Flags likely mistakes before anyone is paid: pay below the minimum wage, no bank account, a big change since last month.
- Moves a run from draft to waiting, approved and paid. The person who sent it can't approve it.
- Gives the bank file, the amount owed to SARS and its due date, and balanced accounting entries.
- Works backwards from a take-home amount to the salary it needs.
- Keeps a record of changes that shows if anything in it was altered.

## Run it

```sh
docker build -t payroll . && docker run --rm -p 8160:8160 payroll
```

Open http://localhost:8160. Without `JDBC_URL` it starts a small PostgreSQL inside the container, and the data goes when the container does. To keep data, set `JDBC_URL`, `DB_USER` and `DB_PASSWORD`.

The tests need an empty PostgreSQL:

```sh
docker network create payroll-net
docker run -d --name payroll-test-db --network payroll-net -e POSTGRES_USER=payroll -e POSTGRES_PASSWORD=test -e POSTGRES_DB=payroll postgres:17-alpine
docker run --rm --network payroll-net -e JDBC_URL=jdbc:postgresql://payroll-test-db:5432/payroll -e DB_PASSWORD=test -v "$PWD":/app -w /app maven:3.9-eclipse-temurin-25 mvn -B test
```

## Design decisions

**Tax is worked out on the year so far, not on the month.** The average month is stretched to a year and taxed, and what was already paid comes off. A raise or a mistake then corrects itself over the next months. A test runs 500 random years, with raises and bonuses, and checks each ends within 5 cents of the tax on the whole year.

**A bonus is taxed as a once-off.** Stretching it to a year would treat it as if it came every month and take far too much. The tax on it is the difference between the year with it and the year without it.

**The calculator knows nothing about databases or dates.** `PayCalculator` takes one input and returns one payslip, so each rule is tested on its own. Tax tables are data in `TaxYear`. A month without a table is refused, never guessed.

**The database enforces the important rules too.** A constraint stops one person sending and approving the same run. Triggers refuse any change to a payslip once its run is sent, so a bug in the Java code can't alter it.

**Drafts are worked out when you look. Sent runs are stored.** A draft always reflects the latest salary. From the moment it's sent, the saved payslip is what counts, so later changes can't rewrite history.

**Money is whole cents.** Fractions exist only inside a sum and are rounded once.

**One change at a time for each company.** Each change locks the company's row. That's simple and correct, and a payroll has few people changing it at once. Ten simultaneous "send" clicks send it once.

## Limits

- No fringe benefits, travel allowances, lump sums, tax directives, garnishee orders, ETI or COIDA.
- Bonuses and overtime don't count towards the retirement contribution.
- Someone who joins part-way through the tax year is taxed as if they earn the same all year. That is the usual rule, and SARS settles any difference.
- The bank file is a plain CSV with the last four digits of each account, not a real bank's format.
- The record of changes shows tampering by someone who edits a record. Someone with full control of the database could rebuild the whole chain.
- There are no logins. Visitors switch between two people to see how approval works.

## Where the figures come from

- [Tax rates, rebates and thresholds](https://www.sars.gov.za/tax-rates/income-tax/rates-of-tax-for-individuals/) and [medical credits](https://www.sars.gov.za/tax-rates/medical-tax-credit-rates/), SARS
- [Retirement contribution limit of R430 000](https://www.sars.gov.za/about/sars-tax-and-customs-system/budget/budget-2026-frequently-asked-questions/), SARS
- [Minimum wage of R30.23 an hour](https://www.sanews.gov.za/south-africa/national-minimum-wage-rise-r3023-hour-march), SA News

Java 25, Spring Boot, PostgreSQL, Flyway, React, TypeScript.
