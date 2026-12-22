import { Link } from "react-router-dom"
import { ContactLink, LegalPage } from "./LegalPage"

/** Privacy policy, served at /privacy. */
export default function Privacy() {
    return (
        <LegalPage title="Privacy Policy" updated="December 7, 2026">
            <p>
                Beacc tracks your goals from the apps you already use and lets
                you compete with friends. This policy explains what we collect
                to do that, who can see it, and how to get rid of it. The short
                version: we collect only what the app needs, we never sell your
                data, and we don't use it for advertising.
            </p>

            <h2>What we collect</h2>
            <p>
                <strong>Your account.</strong> Your username, email address, a
                one-way hash of your password (we never store the password
                itself), your timezone, and the color you pick for competitions.
            </p>
            <p>
                <strong>Sign in with Apple or Google.</strong> If you use one,
                it shares your email address (with Apple, possibly a private
                relay address) and an ID for your account there, which is all we
                keep from it. We use them only to sign you in. Disconnecting it
                in Settings, or deleting your account, removes them, and with
                Apple also revokes Beacc's access in your Apple ID settings.
            </p>
            <p>
                <strong>Health and fitness data.</strong> If you connect Apple
                Health on iPhone or Health Connect on Android, the app reads
                only what your goals need and sends us summaries: your steps and
                distance for each day, how long you slept each night (the time
                actually asleep), and your workouts (their type, when each
                happened, how long it lasted, and the active calories burned).
                For workouts from the last week, it also sends what shows they
                happened: your average and highest heart rate during the
                workout, its distance, and the device and app that recorded it.
                We don't read routes, locations, or your heart rate outside a
                workout, or any other health data. You choose which categories
                to allow, and you can revoke access at any time in the Health
                app or in Health Connect.
            </p>
            <p>
                On Android, Health Connect can't tell the app when new data
                arrives, so if you allow reading in the background the app
                checks for new data periodically (at most every 15 minutes, when
                Android allows it) to keep your goals and competitions up to
                date while the app is closed.
            </p>
            <p>
                <strong>Screen time.</strong> If you set a screen time goal, the
                app sends us your total screen time for each day, from Screen
                Time on iPhone or Android's usage access. We don't receive which
                apps or websites you used.
            </p>
            <p>
                <strong>GitHub, LeetCode and Chess.com.</strong> If you link
                these, you give us your public username. We use it to look up
                your public activity: how many commits you made on GitHub and in
                which public repositories, which LeetCode problems you solved,
                and how many Chess.com games you finished, won or drew. We don't
                read commit messages, code or game moves, and we don't ask for
                access to your accounts or any private data.
            </p>
            <p>
                <strong>Your profile picture.</strong> If you add one, we store
                a resized copy. Anyone in a competition with you can see it.
            </p>
            <p>
                <strong>Your bio.</strong> If you write one for your profile, we
                store it until you change or clear it. Anyone in a competition
                with you can see it.
            </p>
            <p>
                <strong>Workout photos.</strong> A workout you log yourself
                needs a photo as proof, taken with your camera or chosen from
                your photos. You can also add one, if you like, to a workout
                from Apple Health or Health Connect. We store a resized copy
                without its metadata (such as where it was taken) until you
                remove the photo or delete the workout. The app only uses your
                camera or photos when you choose to.
            </p>
            <p>
                <strong>Workout captions.</strong> You can write a caption on a
                workout if you like. We store it until you clear it or delete
                the workout. Anyone who can see the workout's update can see it.
            </p>
            <p>
                <strong>Comments.</strong> The comments you write on updates,
                and a resized copy, without its metadata, of any photo you add
                to them, until you or the update's owner delete them.
            </p>
            <p>
                <strong>What you create.</strong> Your goals, habits and the
                days you check them off, your streak, and the competitions you
                create or join.
            </p>
            <p>
                <strong>Notifications.</strong> If you allow notifications, we
                store your device's push token so we can send them, along with
                which kinds you've turned off.
            </p>
            <p>
                <strong>Feedback.</strong> If you send feedback from the app, we
                keep your message, whether it's about a bug, an idea or
                something else, and the app version and platform (iPhone or
                Android) it was sent from.
            </p>
            <p>
                We don't use third-party analytics, advertising, or tracking
                tools, and the website doesn't use tracking cookies. It keeps
                your sign-in on your own device so you stay signed in.
            </p>

            <h2>How we use it</h2>
            <ul>
                <li>To track progress on your goals, habits and streak.</li>
                <li>
                    To rank you and show your progress in competitions you join.
                </li>
                <li>To show your updates in the feed, and who liked them.</li>
                <li>To send the notifications you've allowed.</li>
                <li>To read and reply to the feedback you send.</li>
                <li>To keep your account secure and the service running.</li>
            </ul>
            <p>
                Health and screen time data is used only to provide these
                features. It is never used for advertising, never sold, never
                shared with data brokers or other third parties, and never used
                to train AI models or to decide anyone's eligibility for credit,
                insurance or employment.
            </p>
            <p>
                Beacc's use of information received from Health Connect adheres
                to the{" "}
                <a href="https://support.google.com/googleplay/android-developer/answer/12991134">
                    Health Connect Permissions policy
                </a>
                , including the Limited Use requirements.
            </p>

            <h2>Who can see it</h2>
            <p>
                <strong>Members of your competitions.</strong> When you join a
                competition, the other members can see your profile (your
                username, profile picture, bio and when you joined Beacc), your
                color, streak, and your progress on that competition's shared
                goals. Your profile also shows them your updates from your
                personal goals; to keep those to yourself, turn off "Show my
                personal goals" on your profile. They don't see your habits, or
                the goals of competitions they aren't in. Leaving a competition
                stops sharing with it.
            </p>
            <p>
                <strong>Your feed.</strong> Members of a competition also see
                updates for each source that competition has a goal on, from
                after you've both joined. Depending on the source, an update can
                show your commit count and public repository names, the LeetCode
                problems you solved, your Chess.com games, a workout's type,
                length, calories and whether you logged it yourself, or your
                total steps, distance, sleep or screen time when you meet a
                goal. A workout's update also shows its proof: its photo, if it
                has one, and the heart rate, distance, device and app recorded
                with one from Apple Health or Health Connect. To show them only
                totals, turn off "Show details in the feed" in Settings; the
                proof still shows, since it's how they know a workout happened.
            </p>
            <p>
                <strong>Likes and comments.</strong> Anyone who can see an
                update can like it or comment on it, and see its comments from
                the people they share a competition with. You'll see how many
                likes you got.
            </p>
            <p>
                <strong>Reports.</strong> If you report someone's profile
                picture, username, bio, comment or workout photo, we keep the
                report, a copy of what was reported and who sent it, so we can
                review it. The person you report isn't told who reported them.
            </p>
            <p>
                <strong>Feedback.</strong> Only the Beacc team sees the feedback
                you send. It's emailed to us with your username and email
                address, so we can write back.
            </p>
            <p>
                <strong>Service providers.</strong> We host Beacc on Amazon Web
                Services and send notifications through Apple's Push
                Notification service on iPhone and Firebase Cloud Messaging on
                Android. They process data only to run those services for us.
            </p>
            <p>
                <strong>When required.</strong> We may disclose information if
                the law requires it, or to protect the safety of our users or
                the service.
            </p>
            <p>That's it. We don't sell or rent your personal information.</p>

            <h2>How long we keep it</h2>
            <p>
                We keep your data for as long as you have an account. When you
                delete your account, your profile, goals, habits, health and
                activity data, devices, competition memberships, feedback and
                any competitions you own are permanently deleted from our
                database. Copies may remain in encrypted backups for a limited
                time until they expire. Emails we received about your feedback
                stay in our inbox; email <ContactLink /> and we'll delete them
                too.
            </p>

            <h2>Your choices</h2>
            <ul>
                <li>
                    <strong>Delete your account</strong> at any time in the
                    app's Settings. This permanently removes your data.
                </li>
                <li>
                    <strong>Change your email or password</strong>, and connect
                    or disconnect Apple and Google sign-in, in Settings.
                </li>
                <li>
                    <strong>Revoke health access</strong> in the Health app on
                    iPhone, or in Health Connect on Android (Settings → Apps →
                    Health Connect → App permissions → Beacc), or disconnect it
                    in Beacc's Settings.
                </li>
                <li>
                    <strong>Turn off notifications</strong> in Beacc's Settings
                    or your phone's settings.
                </li>
                <li>
                    <strong>Ask for a copy</strong> of your data, or for a
                    correction, by emailing <ContactLink />.
                </li>
            </ul>
            <p>
                Depending on where you live, you may have further rights over
                your data, such as to object to how it's used or to complain to
                a data protection authority. Email us and we'll help.
            </p>

            <h2>Security</h2>
            <p>
                Data travels over encrypted connections, passwords are hashed
                with bcrypt, and sign-in sessions expire and can be revoked. No
                system is perfectly secure, but we work to protect your
                information.
            </p>

            <h2>Children</h2>
            <p>
                Beacc isn't meant for children under 13, and we don't knowingly
                collect their data. If you believe a child has made an account,
                email us and we'll delete it.
            </p>

            <h2>Changes</h2>
            <p>
                If we change this policy, we'll update the date above. For
                significant changes, we'll let you know in the app before they
                take effect.
            </p>

            <h2>Contact</h2>
            <p>
                Questions about your privacy? Email <ContactLink />. See also
                our <Link to="/tos">Terms of Service</Link>.
            </p>
        </LegalPage>
    )
}
