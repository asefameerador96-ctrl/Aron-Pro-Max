# Aron apps 1.0.0

Release facts: tag `app-v1.0.0`, versionCode 10000, the first signed release of the SR, AMO and TSO apps for the final Aron server.
It is built from the commit the tag is on and works with the server of the final environment as deployed on the day of the tag.
The lead completes the two lists below from `CHANGELOG.md` on the day the tag is cut; the facts in this file are already binding.

## English

### New

- This is the first release. The SR app, the AMO app and the TSO app talk to the final Aron server.
- Offers can be limited to the outlets that qualify by their past sales. The app shows such an offer only at those outlets.

### Changed

- The apps no longer use the test server. Sign in again after the update.

### Before you update

- Send all pending records first (the outbox is empty). Records that were not sent to the test server are not moved.
- If a test build is on the phone, this release installs over it. A test build cannot be installed over this release.
- Developer options must be off, or the app does not start.

## বাংলা

### নতুন

- এটি প্রথম রিলিজ। SR অ্যাপ, AMO অ্যাপ এবং TSO অ্যাপ এখন চূড়ান্ত Aron সার্ভারের সাথে কাজ করে।
- আগের বিক্রির ভিত্তিতে যোগ্য আউটলেটের জন্য অফার সীমিত করা যায়। অ্যাপ শুধু সেই আউটলেটে অফারটি দেখায়।

### পরিবর্তন

- অ্যাপগুলো আর টেস্ট সার্ভার ব্যবহার করে না। আপডেটের পর আবার সাইন ইন করুন।

### আপডেটের আগে

- আগে সব অপেক্ষমাণ রেকর্ড পাঠিয়ে নিন (আউটবক্স খালি থাকবে)। টেস্ট সার্ভারে পাঠানো হয়নি এমন রেকর্ড স্থানান্তর হয় না।
- ফোনে টেস্ট বিল্ড থাকলে এই রিলিজ তার উপরে ইনস্টল হয়। এই রিলিজের উপরে টেস্ট বিল্ড ইনস্টল করা যায় না।
- ডেভেলপার অপশন বন্ধ থাকতে হবে, নইলে অ্যাপ চালু হয় না।
