# Aron apps X.Y.Z

Copy this file to `docs/releases/app-vX.Y.Z.md` (the exact tag name), fill every part in both languages, and commit it **before** the
tag is pushed: `release-app.yml` publishes this file as the notes of the GitHub Release and stops when it is missing. Delete this
paragraph in the copy. Write for the person who uses the app, in short plain sentences. No customer names, no phone numbers, no keys.

Release facts: tag `app-vX.Y.Z`, versionCode X*10000 + Y*100 + Z, built from commit (short id), works with server release
`server-vA.B.C` or later.

## English

### New

- (what a rep, an AMO or a TSO can do now that they could not do before)

### Changed

- (what works differently)

### Fixed

- (what was wrong and is right now)

### Before you update

- Send all pending records first (the outbox is empty).
- (anything else the user must do, or "Nothing")

## বাংলা

### নতুন

- (এখন কী করা যায় যা আগে করা যেত না)

### পরিবর্তন

- (কী ভিন্নভাবে কাজ করে)

### সমাধান

- (কী ভুল ছিল এবং এখন ঠিক হয়েছে)

### আপডেটের আগে

- আগে সব অপেক্ষমাণ রেকর্ড পাঠিয়ে নিন (আউটবক্স খালি থাকবে)।
- (ব্যবহারকারীকে আর কিছু করতে হলে লিখুন, না হলে "কিছু না")
