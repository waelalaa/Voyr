import '../models/ride.dart';

class HistoryCsvExporter {
  static String build({
    required List<Ride> rides,
    required Map<String, double> dailyBonuses,
    DateTime? selectedDay,
  }) {
    final filteredRides = selectedDay == null
        ? List<Ride>.from(rides)
        : rides.where((ride) => _sameDay(ride.createdAt, selectedDay)).toList();
    filteredRides.sort((a, b) => b.createdAt.compareTo(a.createdAt));

    final filteredBonuses = dailyBonuses.entries.where((entry) {
      if (selectedDay == null) return entry.value > 0;
      return entry.key == dayKey(selectedDay) && entry.value > 0;
    }).toList()
      ..sort((a, b) => b.key.compareTo(a.key));

    final output = StringBuffer();
    output.writeln(_row(const [
      'Record Type',
      'Date',
      'Time',
      'Original Fare EGP',
      'Final Fare EGP',
      'Pickup km',
      'Trip km',
      'EGP per km',
      'Result',
      'Pickup minutes',
      'Trip minutes',
      'Daily Bonus EGP',
    ]));

    for (final ride in filteredRides) {
      final local = ride.createdAt.toLocal();
      output.writeln(_row([
        ride.isReservation ? 'Reservation' : 'Ride',
        _date(local),
        _time(local),
        ride.fare.toStringAsFixed(2),
        ride.effectiveFare.toStringAsFixed(2),
        ride.pickupKm.toStringAsFixed(1),
        ride.tripKm.toStringAsFixed(1),
        ride.effectiveRate.toStringAsFixed(2),
        ride.isGood ? 'Good' : 'Bad',
        ride.pickupMinutes?.toString() ?? '',
        ride.tripMinutes?.toString() ?? '',
        '',
      ]));
    }

    for (final bonus in filteredBonuses) {
      output.writeln(_row([
        'Bonus',
        bonus.key,
        '',
        '',
        '',
        '',
        '',
        '',
        '',
        '',
        '',
        bonus.value.toStringAsFixed(2),
      ]));
    }

    return output.toString();
  }

  static String fileName(DateTime? selectedDay) {
    final suffix = selectedDay == null ? 'All_Days' : dayKey(selectedDay);
    return 'TripValue_History_$suffix.csv';
  }

  static String dayKey(DateTime value) =>
      '${value.year.toString().padLeft(4, '0')}-'
      '${value.month.toString().padLeft(2, '0')}-'
      '${value.day.toString().padLeft(2, '0')}';

  static bool _sameDay(DateTime a, DateTime b) =>
      a.year == b.year && a.month == b.month && a.day == b.day;

  static String _date(DateTime value) => dayKey(value);

  static String _time(DateTime value) =>
      '${value.hour.toString().padLeft(2, '0')}:'
      '${value.minute.toString().padLeft(2, '0')}:'
      '${value.second.toString().padLeft(2, '0')}';

  static String _row(List<String> values) => values.map(_cell).join(',');

  static String _cell(String value) {
    final needsQuotes = value.contains(',') ||
        value.contains('"') ||
        value.contains('\r') ||
        value.contains('\n');
    if (!needsQuotes) return value;
    return '"${value.replaceAll('"', '""')}"';
  }
}
