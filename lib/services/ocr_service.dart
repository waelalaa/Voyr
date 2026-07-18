import 'package:google_mlkit_text_recognition/google_mlkit_text_recognition.dart';

class OcrRideData {
  final double fare;
  final double pickupDistance;
  final double tripDistance;
  final String rawText;

  const OcrRideData({
    required this.fare,
    required this.pickupDistance,
    required this.tripDistance,
    required this.rawText,
  });
}

class OcrService {
  final TextRecognizer _recognizer =
      TextRecognizer(script: TextRecognitionScript.latin);

  Future<String> readTextFromImage(String imagePath) async {
    final inputImage = InputImage.fromFilePath(imagePath);
    final recognizedText = await _recognizer.processImage(inputImage);
    return recognizedText.text;
  }

  OcrRideData? parseUberRide(String rawText) {
    final text = _normalize(rawText);

    final fare = _extractFare(text);
    final distances = _extractDistances(text);

    if (fare == null || distances.length < 2) {
      return null;
    }

    return OcrRideData(
      fare: fare,
      pickupDistance: distances[0],
      tripDistance: distances[1],
      rawText: text,
    );
  }

  Future<void> close() async {
    await _recognizer.close();
  }

  String _normalize(String input) {
    return input
        .replaceAll('٠', '0')
        .replaceAll('١', '1')
        .replaceAll('٢', '2')
        .replaceAll('٣', '3')
        .replaceAll('٤', '4')
        .replaceAll('٥', '5')
        .replaceAll('٦', '6')
        .replaceAll('٧', '7')
        .replaceAll('٨', '8')
        .replaceAll('٩', '9')
        .replaceAll('٫', '.')
        .replaceAll(',', '.')
        .replaceAll('ج.م.', 'ج.م')
        .replaceAll('ج م', 'ج.م')
        .replaceAll('كـلم', 'كلم')
        .replaceAll('كيلومتر', 'كلم')
        .replaceAll('كم', 'كلم')
        .replaceAll('\u200f', '')
        .replaceAll('\u200e', '')
        .trim();
  }

  double? _extractFare(String text) {
    final patterns = <RegExp>[
      RegExp(r'(\d+(?:\.\d+)?)\s*ج\.م'),
      RegExp(r'(\d+(?:\.\d+)?)\s*EGP', caseSensitive: false),
      RegExp(r'EGP\s*(\d+(?:\.\d+)?)', caseSensitive: false),
    ];

    for (final pattern in patterns) {
      final match = pattern.firstMatch(text);
      if (match != null) {
        return double.tryParse(match.group(1)!);
      }
    }

    return null;
  }

  List<double> _extractDistances(String text) {
    final results = <double>[];

    final kmPattern = RegExp(r'(\d+(?:\.\d+)?)\s*كلم');
    for (final match in kmPattern.allMatches(text)) {
      final value = double.tryParse(match.group(1)!);
      if (value != null) results.add(value);
    }

    if (results.length >= 2) {
      return results;
    }

    final englishKmPattern =
        RegExp(r'(\d+(?:\.\d+)?)\s*km', caseSensitive: false);
    for (final match in englishKmPattern.allMatches(text)) {
      final value = double.tryParse(match.group(1)!);
      if (value != null) results.add(value);
    }

    return results;
  }
}
